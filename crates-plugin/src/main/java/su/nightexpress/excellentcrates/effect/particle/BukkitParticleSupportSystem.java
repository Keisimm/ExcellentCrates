package su.nightexpress.excellentcrates.effect.particle;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import su.nightexpress.engine.bukkit.particle.DefaultParticleSupport;
import su.nightexpress.engine.bukkit.particle.ParticleParseResult;
import su.nightexpress.engine.bukkit.particle.ParticleParser;
import su.nightexpress.engine.bukkit.particle.ParticleSpawnOptions;
import su.nightexpress.engine.bukkit.particle.ParticleSpawner;
import su.nightexpress.engine.bukkit.particle.ParticleSpec;
import su.nightexpress.engine.bukkit.particle.ParticleSupport;
import su.nightexpress.engine.bukkit.particle.codec.ParticleSpecCodec;
import su.nightexpress.nightcore.configuration.codec.ConfigCodec;

/**
 * Pure Bukkit fallback for NightCore's {@code ParticleSystem} when NMS particle
 * reflection fails (e.g. on Paper 26.4+ where {@code ParticleArgument.readParticle} changed).
 */
@NullMarked
public final class BukkitParticleSupportSystem {

    private static final Pattern NUMBER_PATTERN = Pattern.compile("[-+]?\\d+(?:\\.\\d+)?");

    private final ParticleParser          parser;
    private final ParticleSpawner         spawner;
    private final ConfigCodec<ParticleSpec> codec;

    private BukkitParticleSupportSystem(ParticleParser parser,
                                        ParticleSpawner spawner,
                                        ConfigCodec<ParticleSpec> codec) {
        this.parser = parser;
        this.spawner = spawner;
        this.codec = codec;
    }

    public static BukkitParticleSupportSystem create() {
        ParticleParser parser = new BukkitParticleParser();
        ParticleSpawner spawner = new BukkitParticleSpawner();
        ParticleSupport support = DefaultParticleSupport.createStandard(parser);
        ConfigCodec<ParticleSpec> codec = new ParticleSpecCodec(parser, support);
        return new BukkitParticleSupportSystem(parser, spawner, codec);
    }

    public ParticleParser parser() {
        return this.parser;
    }

    public ParticleSpawner spawner() {
        return this.spawner;
    }

    public ConfigCodec<ParticleSpec> codec() {
        return this.codec;
    }

    private record BukkitParticleSpec(Particle particle,
                                      @Nullable Object data,
                                      String serialized,
                                      String optionsPayload) implements ParticleSpec {
    }

    private static final class BukkitParticleSpawner implements ParticleSpawner {

        @Override
        public void spawn(ParticleSpec spec, Location location, ParticleSpawnOptions options) {
            World world = location.getWorld();
            if (world == null) return;

            Object data = spec instanceof BukkitParticleSpec b ? b.data() : null;
            world.spawnParticle(
                spec.particle(), location,
                options.count(), options.offsetX(), options.offsetY(), options.offsetZ(), options.speed(),
                data, false
            );
        }

        @Override
        public void spawn(ParticleSpec spec, Player player, Location location, ParticleSpawnOptions options) {
            Object data = spec instanceof BukkitParticleSpec b ? b.data() : null;
            player.spawnParticle(
                spec.particle(), location,
                options.count(), options.offsetX(), options.offsetY(), options.offsetZ(), options.speed(),
                data, false
            );
        }
    }

    private static final class BukkitParticleParser implements ParticleParser {

        @Override
        public ParticleParseResult tryParse(String rawInput) {
            String trimmed = rawInput.trim();
            if (trimmed.isEmpty()) {
                return new ParticleParseResult.Failure("Particle definition cannot be empty", 0, rawInput);
            }
            if (trimmed.startsWith("/")) {
                trimmed = trimmed.substring(1).trim();
            }
            if (trimmed.toLowerCase(Locale.ROOT).startsWith("particle ")) {
                trimmed = trimmed.substring("particle ".length()).trim();
            }

            int braceStart = trimmed.indexOf('{');
            String idPart = braceStart >= 0 ? trimmed.substring(0, braceStart).trim() : trimmed;
            String payload = braceStart >= 0 ? trimmed.substring(braceStart).trim() : "";

            if (braceStart >= 0 && !payload.endsWith("}")) {
                return new ParticleParseResult.Failure("Unclosed particle options block", trimmed.length(), trimmed);
            }

            NamespacedKey key = NamespacedKey.fromString(idPart);
            if (key == null) {
                return new ParticleParseResult.Failure("Invalid particle identifier: " + idPart, 0, trimmed);
            }

            Particle particle = Registry.PARTICLE_TYPE.get(key);
            if (particle == null) {
                return new ParticleParseResult.Failure("Unknown particle: " + key, 0, trimmed);
            }

            try {
                Object data = parseData(particle, payload);
                return new ParticleParseResult.Success(this.fromBukkit(particle, data));
            }
            catch (IllegalArgumentException ex) {
                return new ParticleParseResult.Failure(
                    ex.getMessage() != null ? ex.getMessage() : "Invalid particle options",
                    Math.max(0, braceStart),
                    trimmed
                );
            }
        }

        @Override
        public ParticleSpec parse(String input) {
            ParticleParseResult result = this.tryParse(input);
            if (result instanceof ParticleParseResult.Success success) {
                return success.spec();
            }
            ParticleParseResult.Failure failure = (ParticleParseResult.Failure) result;
            throw new IllegalArgumentException(failure.formattedMessage());
        }

        @Override
        public ParticleSpec fromBukkit(Particle particle) {
            return this.fromBukkit(particle, null);
        }

        @Override
        public ParticleSpec fromBukkit(Particle particle, @Nullable Object data) {
            Class<?> required = particle.getDataType();
            if (required == Void.class) {
                if (data != null) {
                    throw new IllegalArgumentException("Particle " + particle.getKey() + " does not accept data");
                }
                String keyStr = particle.getKey().asString();
                return new BukkitParticleSpec(particle, null, keyStr, "");
            }

            if (data == null || !required.isInstance(data)) {
                throw new IllegalArgumentException(
                    "Particle " + particle.getKey() + " requires data of type " + required.getSimpleName()
                );
            }

            String payload = formatPayload(data);
            String serialized = particle.getKey().asString() + payload;
            return new BukkitParticleSpec(particle, data, serialized, payload);
        }

        private static @Nullable Object parseData(Particle particle, String payload) {
            Class<?> type = particle.getDataType();
            if (type == Void.class) {
                if (!payload.isEmpty() && !payload.equals("{}")) {
                    throw new IllegalArgumentException("Particle " + particle.getKey() + " does not accept data");
                }
                return null;
            }

            Map<String, String> fields = parseSnbtFields(payload);
            if (type == Particle.DustTransition.class) {
                Color from = parseColor(fields.get("from_color"), Color.RED);
                Color to = parseColor(fields.get("to_color"), Color.BLUE);
                float scale = parseFloat(fields.get("scale"), 1.0f);
                return new Particle.DustTransition(from, to, scale);
            }
            if (type == Particle.DustOptions.class) {
                Color color = parseColor(fields.get("color"), Color.RED);
                float scale = parseFloat(fields.get("scale"), 1.0f);
                return new Particle.DustOptions(color, scale);
            }
            if (type == Particle.Spell.class) {
                Color color = parseColor(fields.get("color"), Color.WHITE);
                float power = parseFloat(fields.get("power"), 1.0f);
                return new Particle.Spell(color, power);
            }
            if (type == Color.class) {
                return parseColor(fields.get("color"), Color.WHITE);
            }
            if (type == Float.class) {
                return parseFloat(fields.get("roll"), 0.0f);
            }
            if (type == Integer.class) {
                return Math.round(parseFloat(fields.get("delay"), 0.0f));
            }
            if (type == BlockData.class) {
                String state = unquote(fields.getOrDefault("block_state", "minecraft:stone"));
                return Bukkit.createBlockData(state);
            }
            if (type == ItemStack.class) {
                String rawItem = unquote(fields.getOrDefault("item", "minecraft:stone"));
                if (rawItem.startsWith("{")) {
                    rawItem = unquote(parseSnbtFields(rawItem).getOrDefault("id", "minecraft:stone"));
                }
                NamespacedKey itemKey = NamespacedKey.fromString(rawItem);
                Material mat = itemKey != null ? Registry.MATERIAL.get(itemKey) : null;
                return new ItemStack(mat != null ? mat : Material.STONE);
            }

            throw new IllegalArgumentException("Unsupported particle data type: " + type.getSimpleName());
        }

        private static String formatPayload(Object data) {
            if (data instanceof Particle.DustTransition t) {
                return String.format(Locale.ROOT,
                    "{from_color:%s,scale:%s,to_color:%s}",
                    formatColorVec(t.getColor()), t.getSize(), formatColorVec(t.getToColor())
                );
            }
            if (data instanceof Particle.DustOptions d) {
                return String.format(Locale.ROOT, "{color:%s,scale:%s}", formatColorVec(d.getColor()), d.getSize());
            }
            if (data instanceof Particle.Spell s) {
                return String.format(Locale.ROOT, "{color:%s,power:%s}", formatColorVec(s.getColor()), s.getPower());
            }
            if (data instanceof Color c) {
                return String.format(Locale.ROOT, "{color:%s}", formatColorVec(c));
            }
            if (data instanceof Float f) {
                return "{roll:" + f + "}";
            }
            if (data instanceof Integer i) {
                return "{delay:" + i + "}";
            }
            if (data instanceof BlockData bd) {
                return "{block_state:\"" + bd.getMaterial().getKey().asString() + "\"}";
            }
            if (data instanceof ItemStack item) {
                return "{item:{id:\"" + item.getType().getKey().asString() + "\"}}";
            }
            return "";
        }

        private static String formatColorVec(Color color) {
            return String.format(
                Locale.ROOT,
                "[%.3ff,%.3ff,%.3ff]",
                color.getRed() / 255.0f,
                color.getGreen() / 255.0f,
                color.getBlue() / 255.0f
            );
        }

        private static Color parseColor(@Nullable String raw, Color fallback) {
            if (raw == null || raw.isBlank()) return fallback;
            String s = unquote(raw.trim());
            if (s.startsWith("#")) {
                int rgb = Integer.parseInt(s.substring(1), 16) & 0xFFFFFF;
                return Color.fromRGB(rgb);
            }
            if (s.startsWith("[")) {
                double[] nums = NUMBER_PATTERN.matcher(s).results()
                    .mapToDouble(m -> Double.parseDouble(m.group()))
                    .toArray();
                if (nums.length >= 3) {
                    int off = nums.length >= 4 ? 1 : 0; // ARGB if 4 channels, RGB if 3
                    boolean normalized = nums[off] <= 1.0 && nums[off + 1] <= 1.0 && nums[off + 2] <= 1.0;
                    int r = toByte(nums[off], normalized);
                    int g = toByte(nums[off + 1], normalized);
                    int b = toByte(nums[off + 2], normalized);
                    return Color.fromRGB(r, g, b);
                }
            }
            try {
                int packed = Integer.parseInt(s);
                return Color.fromRGB(packed & 0xFFFFFF);
            }
            catch (NumberFormatException ignored) {
                return fallback;
            }
        }

        private static int toByte(double val, boolean normalized) {
            int n = normalized ? (int) Math.round(val * 255.0) : (int) Math.round(val);
            return Math.max(0, Math.min(255, n));
        }

        private static float parseFloat(@Nullable String raw, float fallback) {
            if (raw == null || raw.isBlank()) return fallback;
            Matcher m = NUMBER_PATTERN.matcher(raw);
            return m.find() ? Float.parseFloat(m.group()) : fallback;
        }

        private static Map<String, String> parseSnbtFields(String payload) {
            Map<String, String> map = new HashMap<>();
            if (payload.isEmpty() || payload.equals("{}")) return map;

            String inner = payload.substring(1, payload.length() - 1).trim();
            int i = 0;
            while (i < inner.length()) {
                int colon = inner.indexOf(':', i);
                if (colon < 0) break;
                String key = inner.substring(i, colon).trim();
                int valStart = colon + 1;
                int depth = 0;
                boolean inQuotes = false;
                int j = valStart;
                while (j < inner.length()) {
                    char ch = inner.charAt(j);
                    if (ch == '"' && (j == 0 || inner.charAt(j - 1) != '\\')) {
                        inQuotes = !inQuotes;
                    }
                    else if (!inQuotes) {
                        if (ch == '[' || ch == '{') depth++;
                        else if (ch == ']' || ch == '}') depth--;
                        else if (ch == ',' && depth == 0) break;
                    }
                    j++;
                }
                String value = inner.substring(valStart, j).trim();
                map.put(unquote(key), value);
                i = j + 1;
            }
            return map;
        }

        private static String unquote(String s) {
            String t = s.trim();
            if (t.length() >= 2 && ((t.startsWith("\"") && t.endsWith("\"")) || (t.startsWith("'") && t.endsWith("'")))) {
                return t.substring(1, t.length() - 1);
            }
            return t;
        }
    }
}
