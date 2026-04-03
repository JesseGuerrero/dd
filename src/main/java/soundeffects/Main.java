package soundeffects;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rs.cache.Cache;
import com.rs.cache.IndexType;
import com.rs.cache.Store;
import com.rs.cache.loaders.ItemDefinitions;
import com.rs.cache.loaders.sound.SoundEffect;
import com.sun.net.httpserver.HttpServer;

import java.io.*;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.regex.*;

public class Main {

    private static final String CACHE_PATH = "/home/jesse/darkan-worlds/cache";
    private static final String NPC_DATA_PATH = "/home/jesse/darkan-worlds/world-server/data/npcs";
    private static final String ITEM_CONFIG_PATH = "/home/jesse/darkan-worlds/world-server/data/items/config.json";
    private static final String JAVA_SRC_PATH = "/home/jesse/darkan-worlds/world-server/src/main/java/com/rs";
    private static final String WORLD_SERVER_PATH = "/home/jesse/darkan-worlds/world-server";
    private static final int PORT = 40060;

    private static List<Integer> soundIds;
    private static Map<String, Map<Integer, List<String>>> categoryMap;
    private static Map<Integer, List<String>> usageMap;
    private static List<NpcEntry> npcEntries;
    private static List<EquipEntry> equipEntries;
    private static String commitHash;

    private static final String[] NPC_CATEGORIES = {"attackSound", "defendSound", "deathSound"};
    private static final String[] JAVA_FUNCTIONS = {"soundEffect", "playSoundEffect", "playSound"};
    private static final String[] EQUIP_FIELDS = {"equipSound", "dropSound", "defendSound", "attackSounds"};

    record NpcEntry(String name, String path, int attackSound, int defendSound, int deathSound) {
        boolean hasAttack() { return attackSound >= 0; }
        boolean hasDefend() { return defendSound >= 0; }
        boolean hasDeath() { return deathSound >= 0; }
        int soundCount() { return (hasAttack() ? 1 : 0) + (hasDefend() ? 1 : 0) + (hasDeath() ? 1 : 0); }
        List<String> missing() {
            List<String> m = new ArrayList<>();
            if (!hasAttack()) m.add("attackSound");
            if (!hasDefend()) m.add("defendSound");
            if (!hasDeath()) m.add("deathSound");
            return m;
        }
    }

    record EquipEntry(int id, String name, int equipSound, boolean hasAttackSounds) {
        static final int DEFAULT_EQUIP = 2240;
        boolean hasCustomEquip() { return equipSound >= 0 && equipSound != DEFAULT_EQUIP; }
        boolean isWeapon() { return hasAttackSounds; }
        int expectedCount() { return isWeapon() ? 2 : 1; } // weapons: equip+attack, others: equip
        int soundCount() {
            int c = hasCustomEquip() ? 1 : 0;
            if (isWeapon()) c += 1;
            return c;
        }
        List<String> missing() {
            List<String> m = new ArrayList<>();
            if (!hasCustomEquip()) m.add("equipSound");
            return m;
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("Loading cache...");
        Cache.STORE = new Store(CACHE_PATH + File.separator, false);

        System.out.println("Scanning sound effects...");
        soundIds = new ArrayList<>();
        int lastId = Cache.STORE.getIndex(IndexType.SOUND_EFFECTS).getLastArchiveId();
        for (int i = 0; i <= lastId; i++) {
            if (Cache.STORE.getIndex(IndexType.SOUND_EFFECTS).archiveExists(i))
                soundIds.add(i);
        }
        System.out.println("Found " + soundIds.size() + " sound effects");

        commitHash = getCommitHash();

        System.out.println("Scanning usage in world-server...");
        categoryMap = new LinkedHashMap<>();
        for (String c : NPC_CATEGORIES) categoryMap.put(c, new HashMap<>());
        for (String c : JAVA_FUNCTIONS) categoryMap.put(c, new HashMap<>());
        usageMap = new HashMap<>();
        npcEntries = new ArrayList<>();
        equipEntries = new ArrayList<>();
        if (Files.exists(Path.of(NPC_DATA_PATH))) scanNpcData();
        if (Files.exists(Path.of(JAVA_SRC_PATH))) scanJavaSource();
        if (Files.exists(Path.of(ITEM_CONFIG_PATH))) scanEquipmentData();
        npcEntries.sort(Comparator.comparing(NpcEntry::name, String.CASE_INSENSITIVE_ORDER));
        equipEntries.sort(Comparator.comparing(EquipEntry::name, String.CASE_INSENSITIVE_ORDER));
        System.out.println("Found " + usageMap.size() + " used sound IDs, " + npcEntries.size() + " NPCs, " + equipEntries.size() + " items");

        HttpServer server = HttpServer.create(new InetSocketAddress("0.0.0.0", PORT), 0);
        server.createContext("/", ex -> serve(ex, buildSoundPage()));
        server.createContext("/npcs", ex -> serve(ex, buildNpcPage()));
        server.createContext("/equipment", ex -> serve(ex, buildEquipPage()));
        server.createContext("/sound", ex -> {
            String query = ex.getRequestURI().getQuery();
            int id = Integer.parseInt(query.split("=")[1]);
            try {
                SoundEffect effect = SoundEffect.getEffect(id);
                if (effect == null) { ex.sendResponseHeaders(404, -1); return; }
                byte[] wav = effect.toWAV();
                ex.getResponseHeaders().set("Content-Type", "audio/wav");
                ex.sendResponseHeaders(200, wav.length);
                try (OutputStream os = ex.getResponseBody()) { os.write(wav); }
            } catch (Exception e) {
                e.printStackTrace();
                ex.sendResponseHeaders(500, -1);
            }
        });
        server.start();
        System.out.println("Server running at http://localhost:" + PORT);
    }

    private static void serve(com.sun.net.httpserver.HttpExchange ex, String html) throws IOException {
        byte[] page = html.getBytes();
        ex.getResponseHeaders().set("Content-Type", "text/html");
        ex.sendResponseHeaders(200, page.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(page); }
    }

    private static String getCommitHash() {
        try {
            Process p = new ProcessBuilder("git", "rev-parse", "--short", "HEAD")
                    .directory(new File(WORLD_SERVER_PATH)).start();
            String hash = new String(p.getInputStream().readAllBytes()).trim();
            p.waitFor();
            return hash.isEmpty() ? "unknown" : hash;
        } catch (Exception e) {
            return "unknown";
        }
    }

    private static void addUsage(String category, int id, String location) {
        categoryMap.get(category).computeIfAbsent(id, k -> new ArrayList<>()).add(location);
        usageMap.computeIfAbsent(id, k -> new ArrayList<>()).add(location + " (" + category + ")");
    }

    private static int extractSoundField(String content, String field) {
        Matcher m = Pattern.compile("\"" + field + "\"\\s*:\\s*(-?\\d+)").matcher(content);
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    private static String extractName(String content, String filename) {
        Matcher m = Pattern.compile("\"names\"\\s*:\\s*\\[\\s*\"([^\"]+)\"").matcher(content);
        if (m.find()) return m.group(1);
        return filename.replaceAll("\\.json$", "").replace('_', ' ');
    }

    private static void scanNpcData() throws IOException {
        Path root = Path.of(NPC_DATA_PATH);
        Path combatdefsRoot = root.resolve("combatdefs");
        Pattern pattern = Pattern.compile("\"(attackSound|defendSound|deathSound)\"\\s*:\\s*(-?\\d+)");
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (!file.toString().endsWith(".json")) return FileVisitResult.CONTINUE;
                try {
                    String content = Files.readString(file);
                    String rel = "data/npcs/" + root.relativize(file).toString().replace('\\', '/');
                    Matcher m = pattern.matcher(content);
                    while (m.find()) {
                        int id = Integer.parseInt(m.group(2));
                        if (id >= 0) addUsage(m.group(1), id, rel);
                    }
                    if (file.startsWith(combatdefsRoot)) {
                        int attack = extractSoundField(content, "attackSound");
                        int defend = extractSoundField(content, "defendSound");
                        int death = extractSoundField(content, "deathSound");
                        String name = extractName(content, file.getFileName().toString());
                        String path = combatdefsRoot.relativize(file).toString().replace('\\', '/');
                        npcEntries.add(new NpcEntry(name, path, attack, defend, death));
                    }
                } catch (IOException ignored) {}
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void scanJavaSource() throws IOException {
        Path root = Path.of(JAVA_SRC_PATH);
        Path base = Path.of(WORLD_SERVER_PATH);
        Pattern pattern = Pattern.compile(
                "(soundEffect|playSoundEffect|playSound)\\s*\\((?:[^,)]*,\\s*)?(-?\\d+)"
        );
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (!file.toString().endsWith(".java")) return FileVisitResult.CONTINUE;
                try {
                    String content = Files.readString(file);
                    Matcher m = pattern.matcher(content);
                    String rel = base.relativize(file).toString().replace('\\', '/');
                    while (m.find()) {
                        int id = Integer.parseInt(m.group(2));
                        if (id >= 0) addUsage(m.group(1), id, rel);
                    }
                } catch (IOException ignored) {}
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void scanEquipmentData() throws IOException {
        JsonObject root = JsonParser.parseReader(new FileReader(ITEM_CONFIG_PATH)).getAsJsonObject();
        for (var entry : root.entrySet()) {
            int itemId = Integer.parseInt(entry.getKey());
            ItemDefinitions def = ItemDefinitions.getDefs(itemId);
            if (def == null || def.getEquipSlot() == -1) continue; // skip non-equippable
            JsonObject obj = entry.getValue().getAsJsonObject();
            String name = def.getName() != null && !def.getName().equals("null") ? def.getName() :
                    obj.has("uidName") ? obj.get("uidName").getAsString().replace('_', ' ') : "item " + itemId;
            int equipSound = obj.has("equipSound") ? obj.get("equipSound").getAsInt() : -1;
            if (equipSound > 0)
                usageMap.computeIfAbsent(equipSound, k -> new ArrayList<>())
                        .add("item " + itemId + " " + name + " (equipSound)");
            boolean hasAttackSounds = false;
            if (obj.has("attackSounds") && obj.get("attackSounds").isJsonObject()) {
                JsonObject atkSounds = obj.getAsJsonObject("attackSounds");
                if (!atkSounds.entrySet().isEmpty()) {
                    hasAttackSounds = true;
                    for (var as : atkSounds.entrySet()) {
                        int sid = as.getValue().getAsInt();
                        if (sid > 0)
                            usageMap.computeIfAbsent(sid, k -> new ArrayList<>())
                                    .add("item " + itemId + " " + name + " (attackSound)");
                    }
                }
            }
            equipEntries.add(new EquipEntry(itemId, name, equipSound, hasAttackSounds));
        }
    }

    private static String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static String tooltipScript() {
        return """
            <div id="tip"></div>
            <script>
            const tip = document.getElementById('tip');
            document.addEventListener('mouseover', e => {
                const btn = e.target.closest('[data-tip]');
                if (btn) {
                    tip.textContent = btn.dataset.tip;
                    tip.style.display = 'block';
                    const r = btn.getBoundingClientRect();
                    tip.style.left = Math.min(r.left, window.innerWidth - 420) + 'px';
                    tip.style.top = (r.bottom + 4) + 'px';
                }
            });
            document.addEventListener('mouseout', e => {
                if (e.target.closest('[data-tip]')) tip.style.display = 'none';
            });
            </script>
            """;
    }

    private static String nav(String activePage) {
        return "<div class=\"nav\">"
                + "<a href=\"/\"" + ("/".equals(activePage) ? " class=\"active\"" : "") + ">Sound Effects</a>"
                + "<a href=\"/npcs\"" + ("/npcs".equals(activePage) ? " class=\"active\"" : "") + ">NPC Compendium</a>"
                + "<a href=\"/equipment\"" + ("/equipment".equals(activePage) ? " class=\"active\"" : "") + ">Equipment</a>"
                + "</div>";
    }

    private static String commonStyles() {
        return """
            body { background: #1a1a2e; color: #eee; font-family: monospace; margin: 0; display: flex; }
            .sidebar {
                width: 220px; min-width: 220px; background: #0f0f23; padding: 16px;
                border-right: 1px solid #333; height: 100vh; overflow-y: auto;
                box-sizing: border-box; position: sticky; top: 0;
            }
            .sidebar h2 { color: #e94560; font-size: 14px; margin: 0 0 12px; }
            .sidebar h3 { color: #888; font-size: 11px; margin: 14px 0 6px; text-transform: uppercase; letter-spacing: 1px; }
            .stat-row {
                display: flex; justify-content: space-between; align-items: center;
                padding: 5px 8px; margin: 3px 0; border-radius: 3px;
                font-size: 12px; background: #16213e; border: 1px solid #0f3460;
            }
            .stat-row .label { color: #ccc; }
            .stat-row .count { color: #e94560; font-weight: bold; }
            .npc-row { border-color: #2d6a4f; background: #1b2e25; }
            .npc-row .count { color: #52b788; }
            .func-row { border-color: #3a506b; background: #1b2533; }
            .func-row .count { color: #6fa8dc; }
            .total-row { background: #222; border-color: #555; margin-top: 10px; }
            .total-row .count { color: #e94560; }
            .main { flex: 1; padding: 20px; overflow-y: auto; }
            .header { display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px; }
            h1 { color: #e94560; margin: 0; font-size: 20px; }
            .commit { color: #888; font-size: 13px; }
            .nav { margin-bottom: 14px; }
            .nav a {
                color: #888; text-decoration: none; margin-right: 16px; padding: 4px 8px;
                border-radius: 3px; font-size: 13px;
            }
            .nav a:hover { color: #eee; background: #16213e; }
            .nav a.active { color: #e94560; background: #16213e; }
            .grid { display: grid; grid-template-columns: repeat(20, 1fr); gap: 4px; }
            .grid13 { display: grid; grid-template-columns: repeat(13, 1fr); gap: 4px; }
            button {
                padding: 6px 2px; font-size: 11px; cursor: pointer;
                border-radius: 3px; transition: background 0.15s;
                border: 1px solid #333; position: relative;
            }
            #tip {
                display: none; position: fixed; background: #222; color: #ccc;
                padding: 8px 12px; border-radius: 4px; font-size: 11px;
                white-space: pre-line; text-align: left; z-index: 1000;
                min-width: 200px; max-width: 400px; max-height: 200px;
                overflow-y: auto; border: 1px solid #555;
                pointer-events: none;
            }
            .item-all { background: #1b4332; color: #eee; border-color: #2d6a4f; }
            .item-all:hover { background: #2d6a4f; }
            .item-partial { background: #5c4a00; color: #eee; border-color: #8a7200; }
            .item-partial:hover { background: #8a7200; }
            .item-none { background: #3d0000; color: #999; border-color: #5c1010; }
            button.small { font-size: 9px; padding: 4px 2px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
            """;
    }

    private static String buildSoundPage() {
        int usedCount = 0;
        for (int id : soundIds) {
            if (usageMap.containsKey(id)) usedCount++;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html><head><title>Sound Effects</title><style>");
        sb.append(commonStyles());
        sb.append("""
                .used { background: #1b4332; color: #eee; border-color: #2d6a4f; }
                .used:hover { background: #2d6a4f; }
                .unused { background: #3d0000; color: #999; border-color: #5c1010; }
                button.playing { background: #e94560 !important; border-color: #e94560; color: #fff; }
            </style></head><body>
            <div class="sidebar">
                <h2>Statistics</h2>
                <h3>NPC Combat Defs</h3>
            """);

        for (String cat : NPC_CATEGORIES) {
            int count = categoryMap.get(cat).size();
            sb.append("<div class=\"stat-row npc-row\"><span class=\"label\">" + cat + "</span><span class=\"count\">" + count + "</span></div>\n");
        }
        sb.append("<h3>Java Functions</h3>\n");
        for (String cat : JAVA_FUNCTIONS) {
            int count = categoryMap.get(cat).size();
            sb.append("<div class=\"stat-row func-row\"><span class=\"label\">" + cat + "</span><span class=\"count\">" + count + "</span></div>\n");
        }
        sb.append("<div class=\"stat-row total-row\"><span class=\"label\">Total Used</span><span class=\"count\">" + usedCount + "</span></div>\n");
        sb.append("<div class=\"stat-row total-row\"><span class=\"label\">Total Unused</span><span class=\"count\">" + (soundIds.size() - usedCount) + "</span></div>\n");
        sb.append("<div class=\"stat-row total-row\"><span class=\"label\">Total in Cache</span><span class=\"count\">" + soundIds.size() + "</span></div>\n");

        sb.append("</div><div class=\"main\">");
        sb.append("<div class=\"header\"><h1>Sound Effects</h1><span class=\"commit\">world-server @ " + escapeHtml(commitHash) + "</span></div>");
        sb.append(nav("/"));
        sb.append("<div class=\"grid\">\n");

        for (int id : soundIds) {
            List<String> locations = usageMap.get(id);
            if (locations != null) {
                List<String> unique = new ArrayList<>(new LinkedHashSet<>(locations));
                StringBuilder tip = new StringBuilder();
                for (String loc : unique) tip.append(escapeHtml(loc)).append("\n");
                sb.append("<button class=\"used\" data-tip=\"" + tip.toString().trim().replace("\"", "&quot;") + "\" onclick=\"play(this," + id + ")\">" + id + "</button>\n");
            } else {
                sb.append("<button class=\"unused\" onclick=\"play(this," + id + ")\">" + id + "</button>\n");
            }
        }

        sb.append("""
            </div></div>
            <script>
            let current = null;
            function play(btn, id) {
                if (current) { current.pause(); current = null; }
                document.querySelectorAll('button.playing').forEach(b => b.classList.remove('playing'));
                btn.classList.add('playing');
                current = new Audio('/sound?id=' + id);
                current.onended = () => { btn.classList.remove('playing'); current = null; };
                current.play();
            }
            </script>
            """);
        sb.append(tooltipScript());
        sb.append("</body></html>");
        return sb.toString();
    }

    private static String buildNpcPage() {
        int allThree = 0, partial = 0, none = 0;
        for (NpcEntry npc : npcEntries) {
            int c = npc.soundCount();
            if (c == 3) allThree++;
            else if (c > 0) partial++;
            else none++;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html><head><title>NPC Compendium</title><style>");
        sb.append(commonStyles());
        sb.append("</style></head><body>");
        sb.append("""
            <div class="sidebar">
                <h2>NPC Statistics</h2>
                <h3>Sound Coverage</h3>
            """);
        sb.append("<div class=\"stat-row npc-row\"><span class=\"label\">All 3 sounds</span><span class=\"count\">" + allThree + "</span></div>\n");
        sb.append("<div class=\"stat-row\" style=\"border-color:#8a7200;background:#2e2500\"><span class=\"label\">Partial</span><span class=\"count\" style=\"color:#d4a017\">" + partial + "</span></div>\n");
        sb.append("<div class=\"stat-row\" style=\"border-color:#5c1010;background:#2a0000\"><span class=\"label\">No sounds</span><span class=\"count\" style=\"color:#e05555\">" + none + "</span></div>\n");
        sb.append("<div class=\"stat-row total-row\"><span class=\"label\">Total NPCs</span><span class=\"count\">" + npcEntries.size() + "</span></div>\n");

        sb.append("</div><div class=\"main\">");
        sb.append("<div class=\"header\"><h1>NPC Compendium</h1><span class=\"commit\">world-server @ " + escapeHtml(commitHash) + "</span></div>");
        sb.append(nav("/npcs"));
        sb.append("<div class=\"grid13\">\n");

        for (NpcEntry npc : npcEntries) {
            int c = npc.soundCount();
            if (c == 3) {
                sb.append("<button class=\"item-all small\">" + escapeHtml(npc.name()) + "</button>\n");
            } else if (c > 0) {
                String missing = String.join(", ", npc.missing());
                String tip = "Missing: " + escapeHtml(missing) + "\n" + escapeHtml(npc.path());
                sb.append("<button class=\"item-partial small\" data-tip=\"" + tip.replace("\"", "&quot;") + "\">" + escapeHtml(npc.name()) + "</button>\n");
            } else {
                sb.append("<button class=\"item-none small\">" + escapeHtml(npc.name()) + "</button>\n");
            }
        }

        sb.append("</div></div>");
        sb.append(tooltipScript());
        sb.append("</body></html>");
        return sb.toString();
    }

    private static String buildEquipPage() {
        int complete = 0, partial = 0, none = 0;
        for (EquipEntry eq : equipEntries) {
            int c = eq.soundCount();
            if (c == eq.expectedCount()) complete++;
            else if (c > 0) partial++;
            else none++;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html><head><title>Equipment Sounds</title><style>");
        sb.append(commonStyles());
        sb.append("</style></head><body>");
        sb.append("""
            <div class="sidebar">
                <h2>Equipment Stats</h2>
                <h3>Sound Coverage</h3>
            """);
        sb.append("<div class=\"stat-row npc-row\"><span class=\"label\">All sounds</span><span class=\"count\">" + complete + "</span></div>\n");
        sb.append("<div class=\"stat-row\" style=\"border-color:#8a7200;background:#2e2500\"><span class=\"label\">Partial</span><span class=\"count\" style=\"color:#d4a017\">" + partial + "</span></div>\n");
        sb.append("<div class=\"stat-row\" style=\"border-color:#5c1010;background:#2a0000\"><span class=\"label\">No sounds</span><span class=\"count\" style=\"color:#e05555\">" + none + "</span></div>\n");
        sb.append("<div class=\"stat-row total-row\"><span class=\"label\">Total Items</span><span class=\"count\">" + equipEntries.size() + "</span></div>\n");

        sb.append("</div><div class=\"main\">");
        sb.append("<div class=\"header\"><h1>Equipment Sounds</h1><span class=\"commit\">world-server @ " + escapeHtml(commitHash) + "</span></div>");
        sb.append(nav("/equipment"));
        sb.append("<div class=\"grid13\">\n");

        for (EquipEntry eq : equipEntries) {
            int c = eq.soundCount();
            if (c == eq.expectedCount()) {
                sb.append("<button class=\"item-all small\">" + escapeHtml(eq.name()) + "</button>\n");
            } else if (c > 0) {
                String missing = String.join(", ", eq.missing());
                String tip = "ID: " + eq.id() + "\nMissing: " + escapeHtml(missing);
                sb.append("<button class=\"item-partial small\" data-tip=\"" + tip.replace("\"", "&quot;") + "\">" + escapeHtml(eq.name()) + "</button>\n");
            } else {
                String missing = String.join(", ", eq.missing());
                String tip = "ID: " + eq.id() + "\nMissing: " + escapeHtml(missing);
                sb.append("<button class=\"item-none small\" data-tip=\"" + tip.replace("\"", "&quot;") + "\">" + escapeHtml(eq.name()) + "</button>\n");
            }
        }

        sb.append("</div></div>");
        sb.append(tooltipScript());
        sb.append("</body></html>");
        return sb.toString();
    }
}
