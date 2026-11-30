package com.ailabs.kube.k8s;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.ailabs.kube.http.HttpSupport;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Turns API objects into what the model sees: one-line rows, cleaned YAML, masked Secrets. */
public final class KubeObjects {

    /** Jackson 2 on purpose: manifests rely on YAML 1.1 ({@code defaultMode: 0644}), see the pom. */
    private static final YAMLMapper YAML = YAMLMapper.builder()
            .disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
            .enable(YAMLGenerator.Feature.MINIMIZE_QUOTES)
            .enable(YAMLGenerator.Feature.LITERAL_BLOCK_STYLE)
            .build();

    private static final String LAST_APPLIED = "kubectl.kubernetes.io/last-applied-configuration";

    private KubeObjects() {}

    // ------------------------------------------------------------------ cleaning

    /**
     * A copy without managedFields and the last-applied annotation (noise, and the latter can hold
     * Secret data). Secret values are replaced by their size: the agent never returns them.
     */
    public static ObjectNode clean(JsonNode obj, String kind) {
        ObjectNode o = (ObjectNode) obj.deepCopy();
        if (o.path("metadata") instanceof ObjectNode meta) {
            meta.remove("managedFields");
            if (meta.path("annotations") instanceof ObjectNode ann) {
                ann.remove(LAST_APPLIED);
                if (ann.isEmpty()) {
                    meta.remove("annotations");
                }
            }
        }
        if ("Secret".equals(kind) || "Secret".equals(o.path("kind").asString(""))) {
            maskSecret(o);
        }
        return o;
    }

    static void maskSecret(ObjectNode o) {
        for (String field : List.of("data", "stringData")) {
            if (o.path(field) instanceof ObjectNode d) {
                List<String> keys = new ArrayList<>(d.propertyNames());
                for (String k : keys) {
                    String v = d.path(k).asString("");
                    int size = field.equals("data") ? decodedSize(v) : v.length();
                    d.put(k, "<hidden: " + size + " bytes>");
                }
            }
        }
    }

    private static int decodedSize(String b64) {
        try {
            return Base64.getDecoder().decode(b64).length;
        } catch (IllegalArgumentException e) {
            return b64.length();
        }
    }

    public static String yaml(JsonNode n) {
        try {
            return YAML.writeValueAsString(YAML.readTree(n.toString()));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Every document of a YAML (or JSON) text, as the JSON tree the API client works with. */
    public static List<JsonNode> readYaml(String text) throws IOException {
        List<JsonNode> docs = new ArrayList<>();
        try (var it = YAML.readerFor(com.fasterxml.jackson.databind.JsonNode.class)
                .<com.fasterxml.jackson.databind.JsonNode>readValues(text)) {
            while (it.hasNextValue()) {
                docs.add(HttpSupport.JSON.readTree(String.valueOf(it.nextValue())));
            }
        }
        return docs;
    }

    // ------------------------------------------------------------------ rows

    /** One line per object, like the columns of {@code kubectl get}. */
    public static Map<String, Object> row(String kind, JsonNode o) {
        JsonNode meta = o.path("metadata");
        JsonNode spec = o.path("spec");
        JsonNode st = o.path("status");
        Map<String, Object> m = new LinkedHashMap<>();
        if (!meta.path("namespace").asString("").isEmpty()) {
            m.put("namespace", meta.path("namespace").asString(""));
        }
        m.put("name", meta.path("name").asString(""));
        switch (kind) {
            case "Pod" -> {
                m.put("status", podStatus(o));
                int[] rr = readyRestarts(st.path("containerStatuses"));
                m.put("ready", rr[0] + "/" + rr[1]);
                m.put("restarts", rr[2]);
                m.put("node", spec.path("nodeName").asString(""));
                m.put("ip", st.path("podIP").asString(""));
            }
            case "Deployment", "StatefulSet", "ReplicaSet" -> {
                m.put("ready", st.path("readyReplicas").asInt(0) + "/" + spec.path("replicas").asInt(1));
                m.put("upToDate", st.path("updatedReplicas").asInt(0));
                m.put("available", st.path("availableReplicas").asInt(0));
                m.put("images", images(spec.path("template").path("spec")));
            }
            case "DaemonSet" -> {
                m.put("desired", st.path("desiredNumberScheduled").asInt(0));
                m.put("ready", st.path("numberReady").asInt(0));
                m.put("upToDate", st.path("updatedNumberScheduled").asInt(0));
                m.put("available", st.path("numberAvailable").asInt(0));
                m.put("images", images(spec.path("template").path("spec")));
            }
            case "Service" -> {
                m.put("type", spec.path("type").asString("ClusterIP"));
                m.put("clusterIP", spec.path("clusterIP").asString(""));
                List<String> ext = new ArrayList<>();
                st.path("loadBalancer").path("ingress").forEach(i -> ext.add(i.path("ip").asString(i.path("hostname").asString(""))));
                spec.path("externalIPs").forEach(i -> ext.add(i.asString("")));
                if (!ext.isEmpty()) {
                    m.put("external", ext);
                }
                List<String> ports = new ArrayList<>();
                spec.path("ports").forEach(p -> ports.add(p.path("port").asInt(0) + (p.has("nodePort") ? ":" + p.path("nodePort").asInt(0) : "")
                        + "/" + p.path("protocol").asString("TCP") + (p.has("targetPort") ? "->" + p.path("targetPort").asString("") : "")));
                m.put("ports", ports);
                if (spec.has("selector")) {
                    m.put("selector", selectorString(spec.path("selector")));
                }
            }
            case "Ingress" -> {
                m.put("class", spec.path("ingressClassName").asString(""));
                List<String> hosts = new ArrayList<>();
                spec.path("rules").forEach(r -> hosts.add(r.path("host").asString("*")));
                m.put("hosts", hosts);
                List<String> addr = new ArrayList<>();
                st.path("loadBalancer").path("ingress").forEach(i -> addr.add(i.path("ip").asString(i.path("hostname").asString(""))));
                m.put("address", addr);
            }
            case "Node" -> m.putAll(nodeRow(o));
            case "Namespace", "PersistentVolume" -> {
                m.put("status", st.path("phase").asString(""));
                if (kind.equals("PersistentVolume")) {
                    m.put("capacity", spec.path("capacity").path("storage").asString(""));
                    m.put("claim", spec.path("claimRef").path("namespace").asString("") + "/" + spec.path("claimRef").path("name").asString(""));
                    m.put("storageClass", spec.path("storageClassName").asString(""));
                    m.put("reclaimPolicy", spec.path("persistentVolumeReclaimPolicy").asString(""));
                }
            }
            case "PersistentVolumeClaim" -> {
                m.put("status", st.path("phase").asString(""));
                m.put("volume", spec.path("volumeName").asString(""));
                m.put("capacity", st.path("capacity").path("storage").asString(spec.path("resources").path("requests").path("storage").asString("")));
                m.put("storageClass", spec.path("storageClassName").asString(""));
            }
            case "Job" -> {
                m.put("completions", st.path("succeeded").asInt(0) + "/" + spec.path("completions").asInt(1));
                m.put("active", st.path("active").asInt(0));
                m.put("failed", st.path("failed").asInt(0));
            }
            case "CronJob" -> {
                m.put("schedule", spec.path("schedule").asString(""));
                m.put("suspend", spec.path("suspend").asBoolean(false));
                m.put("active", st.path("active").size());
                m.put("lastSchedule", st.path("lastScheduleTime").asString(""));
            }
            case "Secret" -> {
                m.put("type", o.path("type").asString(""));
                m.put("keys", fieldNames(o.path("data")));
            }
            case "ConfigMap" -> m.put("keys", fieldNames(o.path("data")));
            case "HorizontalPodAutoscaler" -> {
                m.put("target", spec.path("scaleTargetRef").path("kind").asString("") + "/" + spec.path("scaleTargetRef").path("name").asString(""));
                m.put("replicas", st.path("currentReplicas").asInt(0) + " (min " + spec.path("minReplicas").asInt(1)
                        + ", max " + spec.path("maxReplicas").asInt(0) + ")");
            }
            case "Event" -> {
                m.put("type", o.path("type").asString(""));
                m.put("reason", o.path("reason").asString(""));
                m.put("object", o.path("involvedObject").path("kind").asString("") + "/" + o.path("involvedObject").path("name").asString(""));
                m.put("message", o.path("message").asString(""));
            }
            default -> {
                String ready = conditionSummary(st.path("conditions"));
                if (!ready.isEmpty()) {
                    m.put("conditions", ready);
                }
                if (st.has("phase")) {
                    m.put("phase", st.path("phase").asString(""));
                }
            }
        }
        m.put("age", age(meta.path("creationTimestamp").asString("")));
        return m;
    }

    /** The STATUS column of {@code kubectl get pods}. */
    public static String podStatus(JsonNode p) {
        JsonNode st = p.path("status");
        String reason = st.path("reason").asString(st.path("phase").asString("Unknown"));
        boolean initializing = false;
        int i = 0;
        for (JsonNode cs : st.path("initContainerStatuses")) {
            JsonNode term = cs.path("state").path("terminated");
            if (!term.isMissingNode() && term.path("exitCode").asInt(0) == 0) {
                i++;
                continue;
            }
            String r = !term.isMissingNode() ? term.path("reason").asString("Error")
                    : cs.path("state").path("waiting").path("reason").asString("");
            reason = "Init:" + (r.isEmpty() || r.equals("PodInitializing") ? i + "/" + st.path("initContainerStatuses").size() : r);
            initializing = true;
            break;
        }
        if (!initializing) {
            for (JsonNode cs : st.path("containerStatuses")) {
                JsonNode w = cs.path("state").path("waiting");
                JsonNode t = cs.path("state").path("terminated");
                if (!w.path("reason").asString("").isEmpty()) {
                    reason = w.path("reason").asString("");
                } else if (!t.isMissingNode()) {
                    reason = t.path("reason").asString(t.path("signal").asInt(0) != 0 ? "Signal:" + t.path("signal").asInt(0)
                            : "ExitCode:" + t.path("exitCode").asInt(0));
                }
            }
        }
        if (p.path("metadata").hasNonNull("deletionTimestamp")) {
            reason = "Terminating";
        }
        return reason;
    }

    /** {ready, total, restarts} over container statuses. */
    public static int[] readyRestarts(JsonNode statuses) {
        int ready = 0;
        int total = 0;
        int restarts = 0;
        for (JsonNode cs : statuses) {
            total++;
            if (cs.path("ready").asBoolean(false)) {
                ready++;
            }
            restarts += cs.path("restartCount").asInt(0);
        }
        return new int[] {ready, total, restarts};
    }

    public static Map<String, Object> nodeRow(JsonNode n) {
        Map<String, Object> m = new LinkedHashMap<>();
        String ready = "Unknown";
        List<String> pressure = new ArrayList<>();
        for (JsonNode c : n.path("status").path("conditions")) {
            String type = c.path("type").asString("");
            if (type.equals("Ready")) {
                ready = c.path("status").asString("").equals("True") ? "Ready" : "NotReady";
            } else if (c.path("status").asString("").equals("True")) {
                pressure.add(type);
            }
        }
        if (n.path("spec").path("unschedulable").asBoolean(false)) {
            ready += ",SchedulingDisabled";
        }
        m.put("status", ready);
        if (!pressure.isEmpty()) {
            m.put("problems", pressure);
        }
        List<String> roles = new ArrayList<>();
        n.path("metadata").path("labels").propertyNames().forEach(l -> {
            if (l.startsWith("node-role.kubernetes.io/")) {
                roles.add(l.substring("node-role.kubernetes.io/".length()));
            }
        });
        m.put("roles", roles);
        JsonNode info = n.path("status").path("nodeInfo");
        m.put("version", info.path("kubeletVersion").asString(""));
        n.path("status").path("addresses").forEach(a -> {
            if (a.path("type").asString("").equals("InternalIP")) {
                m.put("internalIP", a.path("address").asString(""));
            }
        });
        m.put("os", info.path("osImage").asString(""));
        m.put("runtime", info.path("containerRuntimeVersion").asString(""));
        JsonNode alloc = n.path("status").path("allocatable");
        m.put("allocatable", Map.of("cpu", alloc.path("cpu").asString(""), "memory", alloc.path("memory").asString(""),
                "pods", alloc.path("pods").asString("")));
        List<String> taints = new ArrayList<>();
        n.path("spec").path("taints").forEach(t -> taints.add(t.path("key").asString("")
                + (t.hasNonNull("value") ? "=" + t.path("value").asString("") : "") + ":" + t.path("effect").asString("")));
        if (!taints.isEmpty()) {
            m.put("taints", taints);
        }
        return m;
    }

    public static Map<String, String> images(JsonNode podSpec) {
        Map<String, String> m = new LinkedHashMap<>();
        podSpec.path("initContainers").forEach(c -> m.put("init:" + c.path("name").asString(""), c.path("image").asString("")));
        podSpec.path("containers").forEach(c -> m.put(c.path("name").asString(""), c.path("image").asString("")));
        return m;
    }

    public static List<String> conditions(JsonNode conditions) {
        List<String> out = new ArrayList<>();
        for (JsonNode c : conditions) {
            String reason = c.path("reason").asString("");
            String msg = c.path("message").asString("");
            out.add(c.path("type").asString("") + "=" + c.path("status").asString("")
                    + (reason.isEmpty() ? "" : " " + reason) + (msg.isEmpty() ? "" : ": " + HttpSupport.truncate(msg, 300)));
        }
        return out;
    }

    static String conditionSummary(JsonNode conditions) {
        List<String> out = new ArrayList<>();
        conditions.forEach(c -> out.add(c.path("type").asString("") + "=" + c.path("status").asString("")));
        return String.join(",", out);
    }

    /** matchLabels as {@code a=b,c=d}; for a Service the selector map itself. */
    public static String selectorString(JsonNode labels) {
        List<String> parts = new ArrayList<>();
        labels.properties().forEach(e -> parts.add(e.getKey() + "=" + e.getValue().asString("")));
        return String.join(",", parts);
    }

    /** Label selector of a workload (Deployment, StatefulSet, DaemonSet, ReplicaSet, Job). */
    public static String workloadSelector(JsonNode workload) {
        JsonNode sel = workload.path("spec").path("selector");
        List<String> parts = new ArrayList<>();
        sel.path("matchLabels").properties().forEach(e -> parts.add(e.getKey() + "=" + e.getValue().asString("")));
        for (JsonNode ex : sel.path("matchExpressions")) {
            List<String> vals = new ArrayList<>();
            ex.path("values").forEach(v -> vals.add(v.asString("")));
            String key = ex.path("key").asString("");
            switch (ex.path("operator").asString("")) {
                case "In" -> parts.add(key + " in (" + String.join(",", vals) + ")");
                case "NotIn" -> parts.add(key + " notin (" + String.join(",", vals) + ")");
                case "Exists" -> parts.add(key);
                case "DoesNotExist" -> parts.add("!" + key);
                default -> { }
            }
        }
        if (parts.isEmpty()) {
            throw new IllegalStateException(workload.path("metadata").path("name").asString("") + " has no label selector");
        }
        return String.join(",", parts);
    }

    static List<String> fieldNames(JsonNode n) {
        return new ArrayList<>(n.propertyNames());
    }

    public static String age(String timestamp) {
        if (timestamp == null || timestamp.isEmpty()) {
            return "";
        }
        try {
            return human(Duration.between(Instant.parse(timestamp), Instant.now()));
        } catch (RuntimeException e) {
            return timestamp;
        }
    }

    static String human(Duration d) {
        long s = Math.max(0, d.getSeconds());
        if (s < 120) {
            return s + "s";
        }
        if (s < 7200) {
            return s / 60 + "m";
        }
        if (s < 172800) {
            return s / 3600 + "h" + (s % 3600) / 60 + "m";
        }
        return s / 86400 + "d" + (s % 86400) / 3600 + "h";
    }

    // ------------------------------------------------------------------ quantities

    /** CPU quantity in millicores: {@code 250m}, {@code 2}, {@code 123456789n}. */
    public static double cpuMilli(String q) {
        if (q == null || q.isEmpty()) {
            return 0;
        }
        char last = q.charAt(q.length() - 1);
        String num = q.substring(0, q.length() - 1);
        return switch (last) {
            case 'n' -> Double.parseDouble(num) / 1_000_000;
            case 'u' -> Double.parseDouble(num) / 1_000;
            case 'm' -> Double.parseDouble(num);
            default -> Double.parseDouble(q) * 1000;
        };
    }

    /** Memory quantity in MiB: {@code 128Mi}, {@code 1Gi}, {@code 2048Ki}, {@code 1G}, plain bytes. */
    public static double memMi(String q) {
        if (q == null || q.isEmpty()) {
            return 0;
        }
        String[][] units = {{"Ki", "1024"}, {"Mi", "1048576"}, {"Gi", "1073741824"}, {"Ti", "1099511627776"},
                {"k", "1000"}, {"K", "1000"}, {"M", "1000000"}, {"G", "1000000000"}, {"T", "1000000000000"}};
        for (String[] u : units) {
            if (q.endsWith(u[0])) {
                return Double.parseDouble(q.substring(0, q.length() - u[0].length())) * Double.parseDouble(u[1]) / 1048576;
            }
        }
        return Double.parseDouble(q) / 1048576;
    }
}
