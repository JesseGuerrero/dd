package soundeffects;

import com.google.gson.*;
import com.rs.cache.Cache;
import com.rs.cache.IndexType;
import com.rs.cache.Store;
import com.rs.cache.loaders.ItemDefinitions;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.regex.*;

/**
 * Run locally where world-server exists to export 3 JSON data files:
 *   data/soundids.json  - sound usage from NPC defs, Java source, and equipment
 *   data/npcs.json      - NPC combat def sound coverage
 *   data/equipment.json - equipment sound coverage
 *
 * Usage: gradle run -PmainClass=soundeffects.ExportData -Pcache=path/to/cache -Pserver=path/to/world-server
 */
public class ExportData {

    public static void main(String[] args) throws Exception {
        String cachePath = System.getProperty("cache", "C:\\Users\\jesse\\IdeaProjects\\cache");
        String serverPath = System.getProperty("server", "C:\\Users\\jesse\\Projects\\world-server");
        String npcDataPath = serverPath + File.separator + "data" + File.separator + "npcs";
        String itemConfigPath = serverPath + File.separator + "data" + File.separator + "items" + File.separator + "config.json";
        String javaSrcPath = serverPath + File.separator + "src" + File.separator + "main" + File.separator + "java" + File.separator + "com" + File.separator + "rs";
        String outDir = "data";

        System.out.println("Loading cache from: " + cachePath);
        Cache.STORE = new Store(cachePath + File.separator, false);

        // Get commit hash
        String commitHash = "unknown";
        try {
            Process p = new ProcessBuilder("git", "rev-parse", "--short", "HEAD").directory(new File(serverPath)).start();
            commitHash = new String(p.getInputStream().readAllBytes()).trim();
            p.waitFor();
        } catch (Exception ignored) {}

        Files.createDirectories(Path.of(outDir));
        Gson gson = new GsonBuilder().setPrettyPrinting().create();

        // === Sound IDs ===
        System.out.println("Exporting sound IDs...");
        Map<Integer, List<String>> usageMap = new HashMap<>();
        Map<String, Integer> categoryCounts = new LinkedHashMap<>();

        // NPC combat defs
        String[] npcCats = {"attackSound", "defendSound", "deathSound"};
        Map<String, Set<Integer>> catUnique = new LinkedHashMap<>();
        for (String c : npcCats) catUnique.put(c, new HashSet<>());

        String[] javaFuncs = {"soundEffect", "playSoundEffect", "playSound"};
        for (String c : javaFuncs) catUnique.put(c, new HashSet<>());

        // Scan NPC data
        Path npcRoot = Path.of(npcDataPath);
        Pattern npcPattern = Pattern.compile("\"(attackSound|defendSound|deathSound)\"\\s*:\\s*(-?\\d+)");
        Files.walkFileTree(npcRoot, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (!file.toString().endsWith(".json")) return FileVisitResult.CONTINUE;
                try {
                    String content = Files.readString(file);
                    String rel = "data/npcs/" + npcRoot.relativize(file).toString().replace('\\', '/');
                    Matcher m = npcPattern.matcher(content);
                    while (m.find()) {
                        int id = Integer.parseInt(m.group(2));
                        if (id >= 0) {
                            usageMap.computeIfAbsent(id, k -> new ArrayList<>()).add(rel + " (" + m.group(1) + ")");
                            catUnique.get(m.group(1)).add(id);
                        }
                    }
                } catch (IOException ignored) {}
                return FileVisitResult.CONTINUE;
            }
        });

        // Scan Java source
        Path srcRoot = Path.of(javaSrcPath);
        Path base = Path.of(serverPath);
        Pattern javaPattern = Pattern.compile("(soundEffect|playSoundEffect|playSound)\\s*\\((?:[^,)]*,\\s*)?(-?\\d+)");
        Files.walkFileTree(srcRoot, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (!file.toString().endsWith(".java")) return FileVisitResult.CONTINUE;
                try {
                    String content = Files.readString(file);
                    Matcher m = javaPattern.matcher(content);
                    String rel = base.relativize(file).toString().replace('\\', '/');
                    while (m.find()) {
                        int id = Integer.parseInt(m.group(2));
                        if (id >= 0) {
                            usageMap.computeIfAbsent(id, k -> new ArrayList<>()).add(rel + " (" + m.group(1) + ")");
                            catUnique.get(m.group(1)).add(id);
                        }
                    }
                } catch (IOException ignored) {}
                return FileVisitResult.CONTINUE;
            }
        });

        // Scan equipment sounds into usageMap
        JsonObject itemRoot = JsonParser.parseReader(new FileReader(itemConfigPath)).getAsJsonObject();
        for (var entry : itemRoot.entrySet()) {
            int itemId = Integer.parseInt(entry.getKey());
            ItemDefinitions def = ItemDefinitions.getDefs(itemId);
            if (def == null || def.getEquipSlot() == -1) continue;
            JsonObject obj = entry.getValue().getAsJsonObject();
            String name = def.getName() != null && !def.getName().equals("null") ? def.getName() : "item " + itemId;
            int equipSound = obj.has("equipSound") ? obj.get("equipSound").getAsInt() : -1;
            if (equipSound > 0)
                usageMap.computeIfAbsent(equipSound, k -> new ArrayList<>()).add("item " + itemId + " " + name + " (equipSound)");
            if (obj.has("attackSounds") && obj.get("attackSounds").isJsonObject()) {
                for (var as : obj.getAsJsonObject("attackSounds").entrySet()) {
                    int sid = as.getValue().getAsInt();
                    if (sid > 0)
                        usageMap.computeIfAbsent(sid, k -> new ArrayList<>()).add("item " + itemId + " " + name + " (attackSound)");
                }
            }
        }

        for (var e : catUnique.entrySet()) categoryCounts.put(e.getKey(), e.getValue().size());

        // Build soundids.json
        List<Integer> allSoundIds = new ArrayList<>();
        int lastId = Cache.STORE.getIndex(IndexType.SOUND_EFFECTS).getLastArchiveId();
        for (int i = 0; i <= lastId; i++) {
            if (Cache.STORE.getIndex(IndexType.SOUND_EFFECTS).archiveExists(i))
                allSoundIds.add(i);
        }

        JsonObject soundOut = new JsonObject();
        soundOut.addProperty("commitHash", commitHash);
        soundOut.add("ids", gson.toJsonTree(allSoundIds));
        soundOut.add("categoryCounts", gson.toJsonTree(categoryCounts));
        // Deduplicate usage
        JsonObject usageOut = new JsonObject();
        for (var e : usageMap.entrySet()) {
            usageOut.add(String.valueOf(e.getKey()), gson.toJsonTree(new ArrayList<>(new LinkedHashSet<>(e.getValue()))));
        }
        soundOut.add("usage", usageOut);
        Files.writeString(Path.of(outDir, "soundids.json"), gson.toJson(soundOut));
        System.out.println("Wrote soundids.json (" + allSoundIds.size() + " IDs, " + usageMap.size() + " used)");

        // === NPCs ===
        System.out.println("Exporting NPC data...");
        JsonArray npcsOut = new JsonArray();
        Path combatdefsRoot = npcRoot.resolve("combatdefs");
        Files.walkFileTree(combatdefsRoot, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (!file.toString().endsWith(".json")) return FileVisitResult.CONTINUE;
                try {
                    String content = Files.readString(file);
                    Matcher m = Pattern.compile("\"names\"\\s*:\\s*\\[\\s*\"([^\"]+)\"").matcher(content);
                    String name = m.find() ? m.group(1) : file.getFileName().toString().replaceAll("\\.json$", "").replace('_', ' ');
                    String path = combatdefsRoot.relativize(file).toString().replace('\\', '/');
                    Matcher sm = Pattern.compile("\"(attackSound|defendSound|deathSound)\"\\s*:\\s*(-?\\d+)").matcher(content);
                    int attack = -1, defend = -1, death = -1;
                    while (sm.find()) {
                        switch (sm.group(1)) {
                            case "attackSound" -> attack = Integer.parseInt(sm.group(2));
                            case "defendSound" -> defend = Integer.parseInt(sm.group(2));
                            case "deathSound" -> death = Integer.parseInt(sm.group(2));
                        }
                    }
                    JsonObject npc = new JsonObject();
                    npc.addProperty("name", name);
                    npc.addProperty("path", path);
                    npc.addProperty("attackSound", attack);
                    npc.addProperty("defendSound", defend);
                    npc.addProperty("deathSound", death);
                    npcsOut.add(npc);
                } catch (IOException ignored) {}
                return FileVisitResult.CONTINUE;
            }
        });
        Files.writeString(Path.of(outDir, "npcs.json"), gson.toJson(npcsOut));
        System.out.println("Wrote npcs.json (" + npcsOut.size() + " NPCs)");

        // === Equipment ===
        System.out.println("Exporting equipment data...");
        JsonArray equipOut = new JsonArray();
        for (var entry : itemRoot.entrySet()) {
            int itemId = Integer.parseInt(entry.getKey());
            ItemDefinitions def = ItemDefinitions.getDefs(itemId);
            if (def == null || def.getEquipSlot() == -1) continue;
            JsonObject obj = entry.getValue().getAsJsonObject();
            String name = def.getName() != null && !def.getName().equals("null") ? def.getName() :
                    obj.has("uidName") ? obj.get("uidName").getAsString().replace('_', ' ') : "item " + itemId;
            int equipSound = obj.has("equipSound") ? obj.get("equipSound").getAsInt() : -1;
            boolean hasAttackSounds = obj.has("attackSounds") && obj.get("attackSounds").isJsonObject()
                    && !obj.getAsJsonObject("attackSounds").entrySet().isEmpty();
            JsonObject eq = new JsonObject();
            eq.addProperty("id", itemId);
            eq.addProperty("name", name);
            eq.addProperty("equipSound", equipSound);
            eq.addProperty("hasAttackSounds", hasAttackSounds);
            equipOut.add(eq);
        }
        Files.writeString(Path.of(outDir, "equipment.json"), gson.toJson(equipOut));
        System.out.println("Wrote equipment.json (" + equipOut.size() + " items)");

        System.out.println("Done! Copy the data/ folder to the deployment.");
    }
}
