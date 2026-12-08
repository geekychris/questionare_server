package com.example.questionnaire.labelhive;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A stand-in for LabelHive's REST API (the three routes the survey app uses), on a local port. Records every request
 * so tests can scan what was sent; units are idempotent by externalId like the real bulk import.
 */
public class FakeLabelHive implements AutoCloseable {

    public record Request(String method, String path, String auth, String body) {
    }

    public static final String TOKEN = "lh_" + java.util.UUID.randomUUID();

    final ObjectMapper json = new ObjectMapper();
    final HttpServer server;
    public final List<Request> requests = new CopyOnWriteArrayList<>();
    public final Map<Long, ObjectNode> jobs = new LinkedHashMap<>();
    public final Map<Long, Map<String, ObjectNode>> units = new LinkedHashMap<>();
    /** jobId to externalId to the consensus/agreement the "workers" produced. */
    final Map<Long, Map<String, ObjectNode>> labelled = new HashMap<>();
    final Set<Long> completed = new HashSet<>();
    long nextJob = 41;
    /** Fail the next N requests whose path contains {@code failPath} with this status. */
    public volatile int failures;
    public volatile int failStatus = 503;
    public volatile String failPath = "";
    public volatile long delayMillis;
    /** externalIds the bulk import rejects (as errors) or reports locked. */
    public final Set<String> rejectExternalIds = new HashSet<>();
    public final Set<String> lockExternalIds = new HashSet<>();

    public FakeLabelHive() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    public synchronized void reset() {
        requests.clear();
        jobs.clear();
        units.clear();
        labelled.clear();
        completed.clear();
        nextJob = 41;
        failures = 0;
        failPath = "";
        delayMillis = 0;
        rejectExternalIds.clear();
        lockExternalIds.clear();
    }

    /** Workers have judged this item: the consensus answer, their agreement and how many judged. */
    public synchronized void label(long jobId, String externalId, String consensusJson, Double agreement, int judgments) {
        try {
            ObjectNode l = json.createObjectNode();
            l.set("consensus", json.readTree(consensusJson));
            if (agreement == null) l.putNull("agreement"); else l.put("agreement", agreement);
            l.put("judgmentCount", judgments);
            labelled.computeIfAbsent(jobId, k -> new HashMap<>()).put(externalId, l);
        } catch (IOException e) {
            throw new IllegalArgumentException(e);
        }
    }

    public synchronized void complete(long jobId) {
        completed.add(jobId);
    }

    public synchronized List<Long> jobIds() {
        return new ArrayList<>(jobs.keySet());
    }

    /** Every request body concatenated: what LabelHive was ever told. */
    public String allBodies() {
        StringBuilder sb = new StringBuilder();
        requests.forEach(r -> sb.append(r.path()).append(' ').append(r.body()).append('\n'));
        return sb.toString();
    }

    private synchronized void handle(HttpExchange ex) throws IOException {
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String path = ex.getRequestURI().getPath();
        String query = ex.getRequestURI().getRawQuery();
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        requests.add(new Request(ex.getRequestMethod(), path + (query == null ? "" : "?" + query), auth, body));
        if (delayMillis > 0) {
            try { Thread.sleep(delayMillis); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        }
        if (!("Bearer " + TOKEN).equals(auth)) {
            send(ex, 401, "{\"error\":\"bad token\"}");
            return;
        }
        if (failures > 0 && path.contains(failPath)) {
            failures--;
            send(ex, failStatus, "{\"error\":\"induced failure, token " + TOKEN + "\"}");
            return;
        }
        try {
            if (path.equals("/api/jobs") && ex.getRequestMethod().equals("POST")) {
                ObjectNode job = (ObjectNode) json.readTree(body);
                long id = nextJob++;
                job.put("id", id);
                job.put("status", "ACTIVE");
                jobs.put(id, job);
                units.put(id, new LinkedHashMap<>());
                send(ex, 200, job.toString());
            } else if (path.matches("/api/jobs/\\d+/units/bulk")) {
                long id = Long.parseLong(path.split("/")[3]);
                int created = 0, unchanged = 0, updated = 0, locked = 0, index = -1;
                ArrayNode errors = json.createArrayNode();
                for (JsonNode u : json.readTree(body).path("units")) {
                    index++;
                    String ext = u.path("externalId").asText();
                    if (rejectExternalIds.contains(ext)) {
                        errors.addObject().put("index", index).put("externalId", ext).put("message", "goldAnswer: choice is not one of the choices");
                        continue;
                    }
                    if (lockExternalIds.contains(ext)) { locked++; continue; }
                    ObjectNode old = units.get(id).get(ext);
                    if (old == null) { created++; } else if (old.equals(u)) { unchanged++; } else { updated++; }
                    units.get(id).put(ext, (ObjectNode) u);
                }
                send(ex, 200, "{\"jobId\":" + id + ",\"created\":" + created + ",\"updated\":" + updated + ",\"unchanged\":" + unchanged
                        + ",\"locked\":" + locked + ",\"errors\":" + errors + "}");
            } else if (path.matches("/api/jobs/\\d+/results")) {
                send(ex, 200, results(Long.parseLong(path.split("/")[3]), query == null ? "" : query));
            } else {
                send(ex, 404, "{\"error\":\"no route\"}");
            }
        } catch (RuntimeException e) {
            send(ex, 400, "{\"error\":\"" + e.getMessage() + "\"}");
        }
    }

    private String results(long id, String query) throws IOException {
        int limit = 500;
        long after = -1;
        for (String p : query.split("&")) {
            if (p.startsWith("limit=")) limit = Integer.parseInt(p.substring(6));
            if (p.startsWith("after=")) after = Long.parseLong(p.substring(6));
        }
        List<Map.Entry<String, ObjectNode>> all = new ArrayList<>(units.getOrDefault(id, Map.of()).entrySet());
        ObjectNode out = json.createObjectNode();
        out.put("jobId", id);
        out.put("status", "ACTIVE");
        long gold = all.stream().filter(e -> e.getValue().hasNonNull("goldAnswer")).count();
        long nonGold = all.size() - gold;
        boolean done = completed.contains(id);
        long judged = labelled.getOrDefault(id, Map.of()).size();
        ObjectNode progress = out.putObject("progress");
        progress.put("totalUnits", all.size());
        progress.put("goldUnits", gold);
        progress.put("nonGoldUnits", nonGold);
        progress.put("completedNonGoldUnits", done ? nonGold : Math.min(nonGold, judged));
        progress.put("completedUnits", done ? all.size() : judged);
        ObjectNode summary = out.putObject("summary");
        summary.put("meanAgreement", 0.8);
        summary.put("goldAttempts", gold > 0 ? 4 : 0);
        if (gold > 0) summary.put("goldAccuracy", 0.75); else summary.putNull("goldAccuracy");
        summary.put("completed", done);
        ArrayNode items = out.putArray("items");
        int start = (int) (after + 1);
        Long next = null;
        for (int i = start; i < all.size(); i++) {
            if (items.size() == limit) { next = (long) (i - 1); break; }
            String ext = all.get(i).getKey();
            ObjectNode l = labelled.getOrDefault(id, Map.of()).get(ext);
            ObjectNode it = items.addObject();
            it.put("unitId", 1000 + i);
            it.put("externalId", ext);
            it.put("status", done ? "COMPLETED" : "OPEN");
            it.put("judgmentCount", l == null ? 0 : l.path("judgmentCount").asInt());
            if (l == null) it.putNull("consensus"); else it.set("consensus", l.get("consensus"));
            if (l == null || l.get("agreement").isNull()) it.putNull("agreement"); else it.set("agreement", l.get("agreement"));
            boolean g = all.get(i).getValue().hasNonNull("goldAnswer");
            it.put("gold", g);
            if (g && l != null) it.put("goldCorrect", l.get("consensus").equals(all.get(i).getValue().get("goldAnswer")));
            else it.putNull("goldCorrect");
        }
        if (next == null) out.putNull("nextCursor"); else out.put("nextCursor", next);
        return out.toString();
    }

    private static void send(HttpExchange ex, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
        if (b.length > 0) ex.getResponseBody().write(b);
        ex.close();
    }
}
