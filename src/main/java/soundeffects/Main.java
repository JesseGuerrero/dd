package soundeffects;

import com.google.gson.*;
import com.rs.cache.Cache;
import com.rs.cache.IndexType;
import com.rs.cache.Store;
import com.rs.cache.loaders.sound.SoundEffect;
import com.sun.net.httpserver.HttpServer;

import java.io.*;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;

public class Main {

    private static final String CACHE_PATH = System.getProperty("cache", "data/../cache");
    private static final String DATA_DIR = System.getProperty("dataDir", "data");
    private static final int PORT = Integer.parseInt(System.getProperty("port", "40060"));

    private static List<Integer> soundIds;
    private static Map<String, Integer> categoryCounts;
    private static Map<Integer, List<String>> usageMap;
    private static List<JsonObject> npcEntries;
    private static List<JsonObject> equipEntries;
    private static String commitHash;

    private static final int DEFAULT_EQUIP = 2240;

    public static void main(String[] args) throws Exception {
        System.out.println("Loading cache from: " + CACHE_PATH);
        Cache.STORE = new Store(CACHE_PATH + File.separator, false);

        System.out.println("Loading data from: " + DATA_DIR);
        loadData();
        System.out.println("Loaded " + soundIds.size() + " sound IDs, " + usageMap.size() + " used, "
                + npcEntries.size() + " NPCs, " + equipEntries.size() + " items");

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
        System.out.println("Server running at http://0.0.0.0:" + PORT);
    }

    private static void loadData() throws IOException {
        Gson gson = new Gson();

        // soundids.json
        JsonObject soundData = JsonParser.parseReader(new FileReader(DATA_DIR + "/soundids.json")).getAsJsonObject();
        commitHash = soundData.get("commitHash").getAsString();
        soundIds = new ArrayList<>();
        for (JsonElement e : soundData.getAsJsonArray("ids")) soundIds.add(e.getAsInt());
        categoryCounts = new LinkedHashMap<>();
        for (var e : soundData.getAsJsonObject("categoryCounts").entrySet())
            categoryCounts.put(e.getKey(), e.getValue().getAsInt());
        usageMap = new HashMap<>();
        for (var e : soundData.getAsJsonObject("usage").entrySet()) {
            List<String> locs = new ArrayList<>();
            for (JsonElement loc : e.getValue().getAsJsonArray()) locs.add(loc.getAsString());
            usageMap.put(Integer.parseInt(e.getKey()), locs);
        }

        // npcs.json
        npcEntries = new ArrayList<>();
        for (JsonElement e : JsonParser.parseReader(new FileReader(DATA_DIR + "/npcs.json")).getAsJsonArray())
            npcEntries.add(e.getAsJsonObject());
        npcEntries.sort(Comparator.comparing(o -> o.get("name").getAsString().toLowerCase()));

        // equipment.json
        equipEntries = new ArrayList<>();
        for (JsonElement e : JsonParser.parseReader(new FileReader(DATA_DIR + "/equipment.json")).getAsJsonArray())
            equipEntries.add(e.getAsJsonObject());
        equipEntries.sort(Comparator.comparing(o -> o.get("name").getAsString().toLowerCase()));
    }

    private static void serve(com.sun.net.httpserver.HttpExchange ex, String html) throws IOException {
        byte[] page = html.getBytes();
        ex.getResponseHeaders().set("Content-Type", "text/html");
        ex.sendResponseHeaders(200, page.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(page); }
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

        String[] npcCats = {"attackSound", "defendSound", "deathSound"};
        for (String cat : npcCats) {
            int count = categoryCounts.getOrDefault(cat, 0);
            sb.append("<div class=\"stat-row npc-row\"><span class=\"label\">" + cat + "</span><span class=\"count\">" + count + "</span></div>\n");
        }
        sb.append("<h3>Java Functions</h3>\n");
        String[] javaFuncs = {"soundEffect", "playSoundEffect", "playSound"};
        for (String cat : javaFuncs) {
            int count = categoryCounts.getOrDefault(cat, 0);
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
                StringBuilder tip = new StringBuilder();
                for (String loc : locations) tip.append(escapeHtml(loc)).append("\n");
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
        for (JsonObject npc : npcEntries) {
            int c = (npc.get("attackSound").getAsInt() >= 0 ? 1 : 0)
                    + (npc.get("defendSound").getAsInt() >= 0 ? 1 : 0)
                    + (npc.get("deathSound").getAsInt() >= 0 ? 1 : 0);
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

        for (JsonObject npc : npcEntries) {
            String name = npc.get("name").getAsString();
            String path = npc.get("path").getAsString();
            int a = npc.get("attackSound").getAsInt(), d = npc.get("defendSound").getAsInt(), dt = npc.get("deathSound").getAsInt();
            int c = (a >= 0 ? 1 : 0) + (d >= 0 ? 1 : 0) + (dt >= 0 ? 1 : 0);
            if (c == 3) {
                sb.append("<button class=\"item-all small\">" + escapeHtml(name) + "</button>\n");
            } else if (c > 0) {
                List<String> missing = new ArrayList<>();
                if (a < 0) missing.add("attackSound");
                if (d < 0) missing.add("defendSound");
                if (dt < 0) missing.add("deathSound");
                String tip = "Missing: " + String.join(", ", missing) + "\n" + escapeHtml(path);
                sb.append("<button class=\"item-partial small\" data-tip=\"" + tip.replace("\"", "&quot;") + "\">" + escapeHtml(name) + "</button>\n");
            } else {
                sb.append("<button class=\"item-none small\">" + escapeHtml(name) + "</button>\n");
            }
        }

        sb.append("</div></div>");
        sb.append(tooltipScript());
        sb.append("</body></html>");
        return sb.toString();
    }

    private static String buildEquipPage() {
        int complete = 0, partial = 0, none = 0;
        for (JsonObject eq : equipEntries) {
            int equipSound = eq.get("equipSound").getAsInt();
            boolean hasAttack = eq.get("hasAttackSounds").getAsBoolean();
            boolean hasCustomEquip = equipSound >= 0 && equipSound != DEFAULT_EQUIP;
            int expected = hasAttack ? 2 : 1;
            int count = (hasCustomEquip ? 1 : 0) + (hasAttack ? 1 : 0);
            if (count == expected) complete++;
            else if (count > 0) partial++;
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

        for (JsonObject eq : equipEntries) {
            String name = eq.get("name").getAsString();
            int itemId = eq.get("id").getAsInt();
            int equipSound = eq.get("equipSound").getAsInt();
            boolean hasAttack = eq.get("hasAttackSounds").getAsBoolean();
            boolean hasCustomEquip = equipSound >= 0 && equipSound != DEFAULT_EQUIP;
            int expected = hasAttack ? 2 : 1;
            int count = (hasCustomEquip ? 1 : 0) + (hasAttack ? 1 : 0);

            if (count == expected) {
                sb.append("<button class=\"item-all small\">" + escapeHtml(name) + "</button>\n");
            } else {
                List<String> missing = new ArrayList<>();
                if (!hasCustomEquip) missing.add("equipSound");
                String tip = "ID: " + itemId + "\nMissing: " + String.join(", ", missing);
                String cls = count > 0 ? "item-partial" : "item-none";
                sb.append("<button class=\"" + cls + " small\" data-tip=\"" + tip.replace("\"", "&quot;") + "\">" + escapeHtml(name) + "</button>\n");
            }
        }

        sb.append("</div></div>");
        sb.append(tooltipScript());
        sb.append("</body></html>");
        return sb.toString();
    }
}
