package com.campusconnect.web;

import com.campusconnect.service.Accounts;
import com.campusconnect.service.Project;
import com.campusconnect.util.CampusException;
import com.campusconnect.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Shared accounts and project chat. Everything is saved to one JSON file. */
public final class ProjectApi {
    private static final int MAX_PROJECTS = 1000;
    private static final int MAX_PROJECTS_PER_USER = 10;

    /** What a request produced: the JSON to send, plus a login cookie to set or clear. */
    public static class Result {
        public final String json;
        public final String newToken;
        public final boolean clearToken;

        private Result(String json, String newToken, boolean clearToken) {
            this.json = json;
            this.newToken = newToken;
            this.clearToken = clearToken;
        }
    }

    private final Accounts accounts = new Accounts();
    private final List<Project> projects = new ArrayList<>(); // newest first
    private static final int MAX_SHARED_MESSAGES = 500;
    private static final class ChatEntry {
        final String from, to, body; final long time;
        ChatEntry(String from, String to, String body, long time) { this.from=from; this.to=to; this.body=body; this.time=time; }
    }
    private final List<ChatEntry> publicMessages = new ArrayList<>();
    private final List<ChatEntry> directMessages = new ArrayList<>();
    private final RateLimiter chatLimit = new RateLimiter(20, 30_000); // per user
    private final Path dataFile;
    private volatile boolean dirty = false;

    /** dataFile may be null (nothing is saved), which is what the tests use. */
    public ProjectApi(Path dataFile) {
        this.dataFile = dataFile;
        accounts.setOnChange(this::markDirty);
        if (dataFile != null) {
            load();
            Thread saver = new Thread(() -> {
                while (true) {
                    try {
                        Thread.sleep(2000);
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (dirty) {
                        saveNow();
                    }
                }
            }, "cc-saver");
            saver.setDaemon(true);
            saver.start();
        }
    }

    public static boolean handles(String path) {
        return path.startsWith("/api/auth/") || path.equals("/api/projects") || path.startsWith("/api/projects/") || path.equals("/api/messenger") || path.startsWith("/api/messenger/");
    }

    /** True only when the supplied session token belongs to a logged-in account. */
    public boolean isAuthenticated(String token) {
        return accounts.usernameFor(token) != null;
    }

    private void markDirty() {
        dirty = true;
    }

    private static String rawString(Map<String, Object> data, String key) {
        Object value = data.get(key);
        return value instanceof String ? (String) value : "";
    }

    public Result route(String method, String path, Map<String, Object> data, String token) throws CampusException {
        // Password hashing is slow, so these calls run without holding this object's lock.
        if (method.equals("POST") && path.equals("/api/auth/register")) {
            String t = accounts.register(Json.getString(data, "username"), rawString(data, "password"),
                    Json.getString(data, "name"));
            return new Result(stateJson(accounts.usernameFor(t)), t, false);
        }
        if (method.equals("POST") && path.equals("/api/auth/login")) {
            String t = accounts.login(Json.getString(data, "username"), rawString(data, "password"));
            return new Result(stateJson(accounts.usernameFor(t)), t, false);
        }
        if (method.equals("POST") && path.equals("/api/auth/logout")) {
            accounts.logout(token);
            return new Result(stateJson(null), null, true);
        }
        String me = accounts.usernameFor(token);
        if (path.equals("/api/messenger") || path.startsWith("/api/messenger/")) return routeMessenger(method, path, data, me);
        return routeProjects(method, path, data, me);
    }


    private synchronized Result routeMessenger(String method, String path, Map<String, Object> data, String me)
            throws CampusException {
        if (me == null) throw new CampusException(401, "Log in first.");
        if (method.equals("GET") && path.equals("/api/messenger")) return new Result(messengerJson(me), null, false);
        if (!method.equals("POST")) throw new CampusException(404, "Not found.");
        String body = Json.getString(data, "body");
        if (body.isEmpty()) throw new CampusException("Write a message first.");
        if (body.length() > 1000) throw new CampusException("Message is too long (max 1000 characters).");
        if (!chatLimit.allow(me)) throw new CampusException(429, "You're sending messages too fast. Wait a moment.");
        if (path.equals("/api/messenger/public/send")) {
            publicMessages.add(new ChatEntry(me, "", body, System.currentTimeMillis()));
            trimMessages(publicMessages);
        } else if (path.equals("/api/messenger/direct/send")) {
            String to = Json.getString(data, "to").toLowerCase(java.util.Locale.ROOT);
            if (to.isEmpty() || to.equals(me) || !accounts.exists(to)) throw new CampusException("Choose a valid student to message.");
            directMessages.add(new ChatEntry(me, to, body, System.currentTimeMillis()));
            trimMessages(directMessages);
        } else throw new CampusException(404, "Not found.");
        markDirty();
        return new Result(messengerJson(me), null, false);
    }

    private static void trimMessages(List<ChatEntry> items) {
        while (items.size() > MAX_SHARED_MESSAGES) items.remove(0);
    }

    private String messengerJson(String me) {
        StringBuilder b = new StringBuilder("{\"publicMessages\":[");
        boolean first = true;
        for (ChatEntry e : publicMessages) {
            if (!first) b.append(','); first = false;
            b.append(messageJson(e, me));
        }
        b.append("],\"users\":[");
        boolean uf = true;
        for (String username : accounts.usernames()) {
            if (username.equals(me)) continue;
            if (!uf) b.append(','); uf = false;
            b.append("{\"username\":").append(Json.quote(username))
             .append(",\"name\":").append(Json.quote(accounts.displayName(username))).append('}');
        }
        b.append("],\"directThreads\":[");
        java.util.LinkedHashSet<String> contacts = new java.util.LinkedHashSet<>();
        for (ChatEntry e : directMessages) {
            if (e.from.equals(me)) contacts.add(e.to);
            else if (e.to.equals(me)) contacts.add(e.from);
        }
        first = true;
        for (String contact : contacts) {
            if (!first) b.append(','); first = false;
            b.append("{\"username\":").append(Json.quote(contact))
             .append(",\"name\":").append(Json.quote(accounts.displayName(contact))).append(",\"messages\":[");
            boolean mf = true;
            for (ChatEntry e : directMessages) {
                if ((e.from.equals(me) && e.to.equals(contact)) || (e.from.equals(contact) && e.to.equals(me))) {
                    if (!mf) b.append(','); mf = false;
                    b.append(messageJson(e, me));
                }
            }
            b.append("]}");
        }
        return b.append("]}").toString();
    }

    private String messageJson(ChatEntry e, String me) {
        return "{\"from\":" + Json.quote(e.from) + ",\"name\":" + Json.quote(accounts.displayName(e.from))
                + ",\"body\":" + Json.quote(e.body) + ",\"time\":" + e.time
                + ",\"mine\":" + e.from.equals(me) + "}";
    }

    private synchronized Result routeProjects(String method, String path, Map<String, Object> data, String me)
            throws CampusException {
        if (method.equals("GET") && path.equals("/api/projects")) {
            return new Result(stateJson(me), null, false);
        }
        if (!method.equals("POST")) {
            throw new CampusException(404, "Not found.");
        }
        if (me == null) {
            throw new CampusException(401, "Log in first.");
        }
        switch (path) {
            case "/api/projects": {
                String title = Json.getString(data, "title");
                if (title.isEmpty()) {
                    throw new CampusException("Give your project a title first.");
                }
                if (title.length() > 80) {
                    throw new CampusException("That title is too long (max 80 characters).");
                }
                String description = Json.getString(data, "description");
                if (description.length() > 500) {
                    throw new CampusException("That description is too long (max 500 characters).");
                }
                int owned = 0;
                for (Project p : projects) {
                    if (p.isOwner(me)) {
                        owned++;
                    }
                }
                if (owned >= MAX_PROJECTS_PER_USER) {
                    throw new CampusException("You can own up to " + MAX_PROJECTS_PER_USER + " projects.");
                }
                if (projects.size() >= MAX_PROJECTS) {
                    throw new CampusException(503, "There are too many projects right now.");
                }
                String type = Json.getString(data, "type");
                if (!java.util.Arrays.asList("study", "project", "research", "club", "opportunity", "faculty").contains(type)) {
                    type = "project";
                }
                int spots = Math.max(2, Math.min(200, Json.getInt(data, "spots", 10)));
                projects.add(0, new Project(me, title, description, type,
                        Json.getString(data, "course"), Json.getString(data, "meeting"), spots,
                        Json.getStrings(data, "skillsNeeded", 30, 50),
                        Json.getStrings(data, "tags", 30, 50)));
                break;
            }
            case "/api/projects/join":
                find(data).join(me);
                break;
            case "/api/projects/leave":
                find(data).leave(me);
                break;
            case "/api/projects/delete": {
                Project p = find(data);
                if (!p.isOwner(me)) {
                    throw new CampusException(403, "Only the owner can delete this project.");
                }
                projects.remove(p);
                break;
            }
            case "/api/projects/send": {
                Project p = find(data);
                if (!p.isMember(me)) {
                    throw new CampusException(403, "Join this project to chat.");
                }
                if (!chatLimit.allow(me)) {
                    throw new CampusException(429, "You're sending messages too fast. Wait a moment.");
                }
                p.post(me, Json.getString(data, "body"));
                break;
            }
            default:
                throw new CampusException(404, "Not found.");
        }
        markDirty();
        return new Result(stateJson(me), null, false);
    }

    private Project find(Map<String, Object> data) throws CampusException {
        int id = Json.getInt(data, "id", -1);
        for (Project p : projects) {
            if (p.getId() == id) {
                return p;
            }
        }
        throw new CampusException(404, "That project doesn't exist.");
    }

    private synchronized String stateJson(String me) {
        StringBuilder sb = new StringBuilder("{\"me\":");
        if (me == null) {
            sb.append("null");
        } else {
            sb.append("{\"username\":").append(Json.quote(me))
                    .append(",\"name\":").append(Json.quote(accounts.displayName(me))).append('}');
        }
        sb.append(",\"projects\":[");
        if (me != null) {
            for (int i = 0; i < projects.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(projects.get(i).toJson(me, accounts));
            }
        }
        return sb.append("]}").toString();
    }

    // ================= Saving and loading =================

    private synchronized String toStorageJson() {
        StringBuilder sb = new StringBuilder("{\"version\":1,\"users\":");
        sb.append(accounts.toStorageJson()).append(",\"projects\":[");
        for (int i = 0; i < projects.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(projects.get(i).toStorageJson());
        }
        sb.append("],\"publicMessages\":[");
        appendStoredMessages(sb, publicMessages);
        sb.append("],\"directMessages\":[");
        appendStoredMessages(sb, directMessages);
        return sb.append("]}").toString();
    }

    private static void appendStoredMessages(StringBuilder sb, List<ChatEntry> items) {
        for (int i=0; i<items.size(); i++) {
            ChatEntry e=items.get(i);
            if (i>0) sb.append(',');
            sb.append("{\"from\":").append(Json.quote(e.from))
              .append(",\"to\":").append(Json.quote(e.to))
              .append(",\"body\":").append(Json.quote(e.body))
              .append(",\"time\":").append(e.time).append('}');
        }
    }

    /** Writes the data file now. Also called when the server shuts down. */
    public void saveNow() {
        if (dataFile == null) {
            return;
        }
        String json;
        synchronized (this) {
            dirty = false;
            json = toStorageJson();
        }
        try {
            Path dir = dataFile.toAbsolutePath().getParent();
            if (dir != null) {
                Files.createDirectories(dir);
            }
            Path temp = dataFile.resolveSibling(dataFile.getFileName() + ".tmp");
            Files.write(temp, json.getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(temp, dataFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, dataFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            System.err.println("Could not save data: " + e.getMessage());
            dirty = true;
        }
    }

    @SuppressWarnings("unchecked")
    private void load() {
        if (!Files.exists(dataFile)) {
            return;
        }
        try {
            Map<String, Object> root = Json.parseObject(new String(Files.readAllBytes(dataFile), StandardCharsets.UTF_8));
            Object users = root.get("users");
            if (users instanceof List) {
                accounts.load((List<Object>) users);
            }
            loadMessages(root.get("publicMessages"), publicMessages);
            loadMessages(root.get("directMessages"), directMessages);
            Object items = root.get("projects");
            if (items instanceof List) {
                for (Object item : (List<Object>) items) {
                    if (item instanceof Map) {
                        Project p = Project.fromMap((Map<String, Object>) item);
                        if (!p.getOwner().isEmpty() && !p.getTitle().isEmpty()) {
                            projects.add(p);
                        }
                    }
                }
            }
            System.out.println("Loaded " + projects.size() + " project(s) from " + dataFile);
        } catch (IOException | CampusException e) {
            Path broken = dataFile.resolveSibling(dataFile.getFileName() + ".corrupt");
            System.err.println("Data file is damaged (" + e.getMessage() + "). Keeping a copy as " + broken);
            try {
                Files.move(dataFile, broken, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
                // nothing more we can do
            }
        }
    }
    
    @SuppressWarnings("unchecked")
    private static void loadMessages(Object raw, List<ChatEntry> target) {
        if (!(raw instanceof List)) return;
        for (Object item : (List<Object>) raw) {
            if (!(item instanceof Map) || target.size() >= MAX_SHARED_MESSAGES) continue;
            Map<String,Object> m=(Map<String,Object>) item;
            String from=Json.getString(m,"from"), to=Json.getString(m,"to"), body=Json.getString(m,"body");
            if (!from.isEmpty() && !body.isEmpty()) target.add(new ChatEntry(from,to,body,Json.getLong(m,"time",System.currentTimeMillis())));
        }
    }
}
