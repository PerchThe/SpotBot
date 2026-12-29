package com.olziedev.spotbot.utils;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves EvergreenChat :sprite:, :mob:, :item:, :block:, :gui:, :effect:, :particle:,
 * :painting:, and :head:<username>: tokens into crisp Minecraft pixel-art BufferedImages
 * for Discord tag previews (1:1 parity with EvergreenChat's SpriteUtil).
 */
public final class MinecraftSpriteResolver {

    public static final Pattern TOKEN_PATTERN = Pattern.compile(":(head:[A-Za-z0-9_]{3,16}|[A-Za-z0-9_]{2,48}):");

    private static final String ASSET_BASE = "https://assets.mcasset.cloud/26.3/assets/minecraft/textures/";
    private static final String ASSET_FALLBACK = "https://assets.mcasset.cloud/26.1/assets/minecraft/textures/";

    private static final BufferedImage MISSING = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
    private static final Map<String, BufferedImage> SPRITE_CACHE = new ConcurrentHashMap<>();

    private static final Map<String, String> SHORTCUTS = mapOf(
            "gap", "golden_apple",
            "egap", "enchanted_golden_apple",
            "totem", "totem_of_undying",
            "pearl", "ender_pearl",
            "shulkerbox", "shulker_box",
            "pick", "diamond_pickaxe",
            "dpick", "diamond_pickaxe",
            "sword", "diamond_sword",
            "netherite", "netherite_ingot",
            "fish", "cod",
            "dragon", "ender_dragon",
            "golem", "iron_golem",
            "skull", "skeleton",
            "fire", "flame",
            "regen", "regeneration",
            "fire_res", "fire_resistance",
            "hero", "hero_of_the_village"
    );

    private static final Map<String, String> INTERNAL_ALIASES = mapOf(
            "creeper_head", "creeper",
            "zombie_head", "zombie",
            "skeleton_skull", "skeleton",
            "wither_skeleton_skull", "wither_skeleton",
            "piglin_head", "piglin",
            "dragon_head", "ender_dragon",
            "snowman", "snow_golem",
            "mushroom_cow", "mooshroom"
    );

    private static final Map<String, String> ALL_MOB_HEADS = new HashMap<>();
    static {
        // Passive / neutral / cute mob faces
        putAll(ALL_MOB_HEADS,
                "cat", "de28d30db3f8c3fe50ca4f26f3075e36f003ae8028135a8cd692f24c9a98ae1b",
                "dog", "cc25d5dc0b5bd91226a3aef3c2d67ab5e57269105de51b399be38bc757f41d",
                "wolf", "72ce161e3205d89e7e4d3ec04d25abfea6231a2277a2bd76f4693f4ce6189a2d",
                "fox", "d8954a42e69e0881ae6d24d4281459c144a0d5a968aed35d6d3d73a3c65d26a",
                "bee", "59ac16f296b461d05ea0785d477033e527358b4f30c266aa02f020157ffca736",
                "axolotl", "5c138f401c67fc2e1e387d9c90a9691772ee486e8ddbf2ed375fc8348746f936",
                "frog", "23ce6f9998ed2da757d1e6372f04efa20e57dfc17c3a06478657bbdf51c2f2a2",
                "panda", "dca096eea506301bea6d4b17ee1605625a6f5082c71f74a639cc940439f47166",
                "pig", "7cdc454eeaa457cef34a89e8b98c28667f81321ee478411773613476236afbe2",
                "cow", "c9ba90526d6d60f1cf0cfbac018b0cb0b30307be0e5ccfbefb6984f706b2632",
                "mooshroom", "2b52841f2fd589e0bc84cbabf9e1c27cb70cac98f8d6b3dd065e55a4dcb70d77",
                "sheep", "b600b92d210e49ff4a10aeb1e411a96e327baaf93d025909e3bf5a8cea768c04",
                "chicken", "de8a410582d1db0f1607eb4d07322deca21df39cb9c33e37034d0dcfe3fc73a5",
                "rabbit", "ffecc6b5e6ea5ced74c46e7627be3f0826327fba26386c6cc7863372e9bc",
                "parrot", "a4ba8d66fecb1992e94b8687d6ab4a5320ab7594ac194a2615ed4df818edbc3",
                "turtle", "0a4050e7aacc4539202658fdc339dd182d7e322f9fbcc4d5f99b5718a",
                "dolphin", "8e9688b950d880b55b7aa2cfcd76e5a0fa94aac6d16f78e833f7443ea29fed3",
                "squid", "49c2c9ce67eb5971cc5958463e6c9abab8e599adc295f4d4249936b0095769dd",
                "glow_squid", "55e2b46e52ac92d419a2ddbcc9cdce7b451cb48ae739d85d607db0502a008ce0",
                "nautilus", "b53d63eb175b00fb35285f4330d0be68a0713db94e00e6fdd85832d41e3a08b",
                "tadpole", "b23ebf26b7a441e10a86fb5c2a5f3b519258a5c5dddd6a1a75549f517332815b",
                "allay", "e50294a1747310f104124c6373cc639b712baa57b7d926297b645188b7bb9ab9",
                "armadillo", "c9c1e96ce985725e22ed6ccf0f4c4810c729a2538b97bda06faeb3b92799c878",
                "sniffer", "87ad920a66e38cc3426a5bff084667e8772116915e298098567c139f222e2c42",
                "camel", "74b8a333dfa92e7e5a95ad4ae2d84b1bafa33dc28c054925277f60e79dafc8c4",
                "horse", "628d1ab4be1e28b7b461fdea46381ac363a7e5c3591c9e5d2683fbe1ec9fcd3",
                "donkey", "63a976c047f412ebc5cb197131ebef30c004c0faf49d8dd4105fca1207edaff3",
                "mule", "a0486a742e7dda0bae61ce2f55fa13527f1c3b334c57c034bb4cf132fb5f5f",
                "llama", "7f832466dcc7d5e7702cdee4cd555dbd39637d20adf9367fb03cfd6888baaae7",
                "trader_llama", "8424780b3c5c5351cf49fb5bf41fcb289491df6c430683c84d7846188db4f84d",
                "goat", "7b0ee70b42c77265b040ba7fb2e5b890cd420e0b81c93a052b8cfb0d74014bf0",
                "polar_bear", "c4fe926922fbb406f343b34a10bb98992cee4410137d3f88099427b22de3ab90",
                "ocelot", "de440058c7e9b57f441c5e2e9538135bc7e42ce5ea039d8c5cdb85a4c2c3a5aa",
                "bat", "6de75a2cc1c950e82f62abe20d42754379dfad6f5ff546e58f1c09061862bb92",
                "strider", "18a9adf780ec7dd4625c9c0779052e6a15a451866623511e4c82e9655714b3c1",
                "happy_ghast", "a1a36cb93d01675c4622dd5c8d872110911ec12c372e89afa8ba03862867f6fb",
                "copper_golem", "d998651718b318a2ca6a4a21ed201f0c65a14d0fcde7dd044bad33116cd5e026",
                "iron_golem", "e13f34227283796bc017244cb46557d64bd562fa9dab0e12af5d23ad699cf697",
                "snow_golem", "e6f20aec528c3968dd8164f9d9336b081b3a2c7ecf189cf73df6f925e5a4ed14",
                "villager", "d14bff1a38c9154e5ec84ce5cf00c58768e068eb42b2d89a6bbd29787590106b",
                "wandering_trader", "5f1379a82290d7abe1efaabbc70710ff2ec02dd34ade386bc00c930c461cf932",
                "sulfur_cube", "ca9570cd1dc43c1e83f36cc4995665513dc2405dad241d2114249e8da976fc3d"
        );
        // Hostile & boss mob faces
        putAll(ALL_MOB_HEADS,
                "creeper", "f2e30e303a54fd4261b9554453101f16d246b013c3398b444ed22ed263a6d58d",
                "skeleton", "c8a2e14d6a5e3752b9ad6340ba79f879a072a62e8c765bc02ce3a4a03b9abb73",
                "wither_skeleton", "4172d85261902aa2da7f7843beea57fe775f5c8927e24ced0c9f39b377110f8d",
                "stray", "c2ada9159293e3f5a0cbe509b16662ce4b85e44097bfc714a61909fdc515b3da",
                "bogged", "a3b9003ba2d05562c75119b8a62185c67130e9282f7acbac4bc2824c21eb95d9",
                "parched", "24aeceff5f26dd8413c5c03547c234ac03108d187af0b9cd834a8ce12598591c",
                "zombie", "79715c68b781c0ad4eb16f9d7cf4590c38503490c9054d1508e232d24b0baba9",
                "husk", "269b9734d0e7bf060fedc6bf7fec64e1f7ad6fc80b0fd8441ad0c7508c850d73",
                "drowned", "c3f7ccf61dbc3f9fe9a6333cde0c0e14399eb2eea71d34cf223b3ace22051",
                "zombie_villager", "37e838ccc26776a217c678386f6a65791fe8cdab8ce9ca4ac6b28397a4d81c22",
                "zombie_horse", "171ce469cba4426c811f69be5d958a09bfb9b1b2bb649d3577a0c2161ad2f524",
                "skeleton_horse", "2704a814f1f50349c2aafc6fbff9e1a26e39ed8bf8881bbe9310ce6486059f0",
                "zombie_nautilus", "fd9a933376da44c3391307cb9f4cf03f16f3a54f495fd5a11bad8a373f9d5720",
                "camel_husk", "750bfc9b2cc40f4d8d0224ccbabac26b338aa947d99dcde769f859b59b8d0b0e",
                "spider", "c87a96a8c23b83b32a73df051f6b84c2ef24d25ba4190dbe74f11138629b5aef",
                "cave_spider", "604d5fcb289fe65b6786682e1c736c3f7b16f39d940e3d2f41cf0040704c6282",
                "enderman", "96c0b36d53fff69a49c7d6f3932f2b0fe948e032226d5e8045ec58408a36e951",
                "endermite", "5bc7b9d36fb92b6bf292be73d32c6c5b0ecc25b44323a541fae1f1e67e393a3e",
                "silverfish", "84a21beeca0744784b8f6e6fbbbabffc8f8a14172a1fa5a8e472c0e0285c3b93",
                "slime", "895aeec6b842ada8669f846d65bc49762597824ab944f22f45bf3bbb941abe6c",
                "magma_cube", "a1c97a06efde04d00287bf20416404ab2103e10f08623087e1b0c1264a1c0f0c",
                "ghast", "de8a38e9afbd3da10d19b577c55c7bfd6b4f2e407e44d4017b23be9167abff02",
                "blaze", "f30c14d1aadffe8d92f9bd8f938e220a15321ec5f39343d5f61e670aa7958631",
                "witch", "20e13d18474fc94ed55aeb7069566e4687d773dac16f4c3f8722fc95bf9f2dfa",
                "pillager", "4aee6bb37cbfc92b0d86db5ada4790c64ff4468d68b84942fde04405e8ef5333",
                "vindicator", "4f6fb89d1c631bd7e79fe185ba1a6705425f5c31a5ff626521e395d4a6f7e2",
                "evoker", "630ce775edb65db8c2741bdfae84f3c0d0285aba93afadc74900d55dfd9504a5",
                "illusioner", "4639d325f4494258a473a93a3b47f34a0c51b3fceaf59fee87205a5e7ff31f68",
                "ravager", "cd20bf52ec390a0799299184fc678bf84cf732bb1bd78fd1c4b441858f0235a8",
                "vex", "869a7c6f0a7358c594c29d3d42cf7b69638ef3b5b3ec1f9d38150c8b2bff7813",
                "guardian", "a0bf34a71e7715b6ba52d5dd1bae5cb85f773dc9b0d457b4bfc5f9dd3cc7c94",
                "elder_guardian", "610e80a014165bade0634f7f96b4784a8b4d802dacc8866534a2b0fb2b655433",
                "shulker", "1433a4b73273a64c8ab2830b0fff777a61a488c92f60f83bfb3e421f428a44",
                "phantom", "746830da5f83a3aaed838a99156ad781a789cfcf13e25beef7f54a86e4fa4",
                "piglin", "c79da5fbf2ae1bd0ffda2b7d5a6d8107772303d246667309ab452032a11f249",
                "piglin_brute", "3e300e9027349c4907497438bac29e3a4c87a848c50b34c21242727b57f4e1cf",
                "zombified_piglin", "7eabaecc5fae5a8a49c8863ff4831aaa284198f1a2398890c765e0a8de18da8c",
                "hoglin", "9bb9bc0f01dbd762a08d9e77c08069ed7c95364aa30ca1072208561b730e8d75",
                "zoglin", "e67e18602e03035ad68967ce090235d8996663fb9ea47578d3a7ebbc42a5ccf9",
                "breeze", "a275728af7e6a29c88125b675a39d88ae9919bb61fdc200337fed6ab0c49d65c",
                "creaking", "77b5be72769ccff1a6cb77c5848e01d7e5704a3d349c0737ff93cb54d02380ac",
                "warden", "cf6481c7c435c34f21dff1043a4c7034c445a383a5435fa1f2a503a348afd62f",
                "wither", "ee280cefe946911ea90e87ded1b3e18330c63a23af5129dfcfe9a8e166588041",
                "ender_dragon", "6f3606ff94dd5275a7aa4e72473e6aafb1fe6b104338a051f067fbbcccc1a263"
        );
        // Variant mob faces
        putAll(ALL_MOB_HEADS,
                "black_cat", "22c1e81ff03e82a3e71e0cd5fbec607e11361089aa47f290d46c8a2c07460d92",
                "calico_cat", "340097271bb680fe981e859e8ba93fea28b813b1042bd277ea3329bec493eef3",
                "ginger_cat", "2113dbd3c6a078a17b4edb78ce07d836c38dace5027d4b0a83fd60e7ca7a0fcb",
                "jellie_cat", "a0db41376ca57df10fcb1539e86654eecfd36d3fe75e8176885e93185df280a5",
                "persian_cat", "ff40c746260ef91c96b27159795e87191ae7ce3d5f767bf8c74faad9689af25d",
                "ragdoll_cat", "dc7a45d25889e3fdf7797cb258e26d4e94f5bc13eef00795dafef2e83e0ab511",
                "siamese_cat", "d5b3f8ca4b3a555ccb3d194449808b4c9d783327197800d4d65974cc685af2ea",
                "tuxedo_cat", "4fd10c8e75f67398c47587d25fc146f311c053cc5d0aeab8790bce36ee88f5f8",
                "white_cat", "21d15ac9558e98b89aca89d3819503f1c5256c2197dd3c34df5aac4d72e7fbed",
                "snow_fox", "41436377eb4c4b4e39fb0e1ed8899fb61ee1814a9169b8d08729ef01dc85d1ba",
                "sleeping_fox", "797538c0e9a8c2c34bc20b03c62124b371e146615c59599b2e5399fd1ee8c082",
                "angry_bee", "e400223f1fa54741d421d7e8046409d5f3e15c7f4364b1b739940208f3b686d4",
                "blue_axolotl", "eef630657e4a279b0b7ea0f67905920af365f9c84ca9f34a32b53343ff629910",
                "cyan_axolotl", "e1c2d0c3b96ad45b466388e028b247aafe36b26b12c411ecb72e9b50ea21e52c",
                "gold_axolotl", "7f80cc1492e44668cccdb40178c3a6689e8dfc0d234e98553fb7debc26fcaeac",
                "wild_axolotl", "4d7efe02012cf31ae2708e7d7df079726575c7ee8504328175fe544708187dce",
                "cold_frog", "ce62e8a048d040eb0533ba26a866cd9c2d0928c931c50b4482ac3a3261fab6f0",
                "warm_frog", "f77314fa038ec31357845a93274b4dc884124686728ffe0ded9c35466aca0aab",
                "brown_panda", "c5d0d45bf992b072cf5c513e06beefe8bdc809c8150f3d14b883796a7b74e406",
                "playful_panda", "b6463e64ce29764db3cb46806cee606afc24bdf0ce14b6660c270a96c787426",
                "worried_panda", "c8e921c57e54dd07337ffba629e72caf3850d836b76562b1bc3bc5949f2d41d",
                "angry_wolf", "34bd1afebc1b631c899bb2751a212c3da8cfa967f2363e54d0ed53c8c4b439e9",
                "black_wolf", "ccaf1c50237cc7956dee2827804603a889885d8b7dc82c4b0613e61b674b2ffa",
                "snowy_wolf", "f3922135c3a445a22a77d612739937d51e6a0cd24791b1c7efef591ed7c7a243",
                "blue_parrot", "aca580b051c63be29da545a9aa7ff7e136df77a81c67dc1ee9e6170c14fb310",
                "cyan_parrot", "2b94f236c4a642eb2bcdc3589b9c3c4a0b5bd5df9cd5d68f37f8c83f8e3f1",
                "green_parrot", "ab9a36c5589f3a2e59c1caa9b3b88fada76732bdb4a7926388a8c088bbbcb",
                "charged_creeper", "44649bdf7ebd6c5476a928cf828f9c3b75d10bab8443a18ff31c748d8fe68e3d",
                "baby_happy_ghast", "239a64ecdce8a38d4d70ad65210496a59fb50d57c5acde89c9e9ef47545ff8c7",
                "oxidized_copper_golem", "d1e2791f850af92271763f32e3d440573952135c73083715665d7adcff9b06c9"
        );
    }

    private static final Map<String, String> HUD_GUI_SPRITES = mapOf(
            "heart", "gui/sprites/hud/heart/full",
            "half_heart", "gui/sprites/hud/heart/half",
            "hardcore_heart", "gui/sprites/hud/heart/hardcore_full",
            "golden_heart", "gui/sprites/hud/heart/absorbing_full",
            "poison_heart", "gui/sprites/hud/heart/poisoned_full",
            "wither_heart", "gui/sprites/hud/heart/withered_full",
            "frozen_heart", "gui/sprites/hud/heart/frozen_full",
            "empty_heart", "gui/sprites/hud/heart/container",
            "hunger", "gui/sprites/hud/food_full",
            "half_hunger", "gui/sprites/hud/food_half",
            "armor", "gui/sprites/hud/armor_full",
            "half_armor", "gui/sprites/hud/armor_half",
            "bubble", "gui/sprites/hud/air",
            "checkmark", "gui/sprites/icon/checkmark",
            "confirm", "gui/sprites/container/beacon/confirm",
            "cross", "gui/sprites/container/beacon/cancel",
            "music", "gui/sprites/icon/music_notes",
            "ping", "gui/sprites/icon/ping_5",
            "info", "gui/sprites/icon/info",
            "news", "gui/sprites/icon/news",
            "search", "gui/sprites/icon/search",
            "link", "gui/sprites/icon/link",
            "lit", "gui/sprites/container/blast_furnace/lit_progress",
            "locked", "gui/sprites/container/cartography_table/locked",
            "notification", "gui/sprites/icon/unseen_notification",
            "globe", "gui/sprites/icon/language"
    );

    private static final Map<String, String> EFFECT_SPRITES = mapOf(
            "speed", "mob_effect/speed",
            "slowness", "mob_effect/slowness",
            "haste", "mob_effect/haste",
            "mining_fatigue", "mob_effect/mining_fatigue",
            "strength", "mob_effect/strength",
            "instant_health", "mob_effect/instant_health",
            "instant_damage", "mob_effect/instant_damage",
            "jump_boost", "mob_effect/jump_boost",
            "nausea", "mob_effect/nausea",
            "regeneration", "mob_effect/regeneration",
            "resistance", "mob_effect/resistance",
            "fire_resistance", "mob_effect/fire_resistance",
            "water_breathing", "mob_effect/water_breathing",
            "invisibility", "mob_effect/invisibility",
            "blindness", "mob_effect/blindness",
            "night_vision", "mob_effect/night_vision",
            "hunger_effect", "mob_effect/hunger",
            "weakness", "mob_effect/weakness",
            "poison", "mob_effect/poison",
            "wither_effect", "mob_effect/wither",
            "health_boost", "mob_effect/health_boost",
            "absorption", "mob_effect/absorption",
            "saturation", "mob_effect/saturation",
            "glowing", "mob_effect/glowing",
            "levitation", "mob_effect/levitation",
            "luck", "mob_effect/luck",
            "unluck", "mob_effect/unluck",
            "slow_falling", "mob_effect/slow_falling",
            "conduit_power", "mob_effect/conduit_power",
            "dolphins_grace", "mob_effect/dolphins_grace",
            "bad_omen", "mob_effect/bad_omen",
            "hero_of_the_village", "mob_effect/hero_of_the_village",
            "darkness", "mob_effect/darkness",
            "trial_omen", "mob_effect/trial_omen",
            "raid_omen", "mob_effect/raid_omen",
            "wind_charged", "mob_effect/wind_charged",
            "weaving", "mob_effect/weaving",
            "oozing", "mob_effect/oozing",
            "infested", "mob_effect/infested"
    );

    private static final Map<String, String> PARTICLE_SPRITES = mapOf(
            "sparkle", "particle/glint",
            "glow", "particle/glow",
            "cherry_petal", "particle/cherry_0",
            "leaf", "particle/leaf_0",
            "pale_leaf", "particle/pale_oak_0",
            "firefly", "particle/firefly",
            "flame", "particle/flame",
            "soul_flame", "particle/soul_fire_flame",
            "lava_pop", "particle/lava",
            "angry", "particle/angry",
            "note", "particle/note",
            "heart_pop", "particle/heart",
            "gold_heart", "particle/goldheart_0",
            "crit", "particle/critical_hit",
            "enchant_crit", "particle/enchanted_hit",
            "explosion", "particle/explosion_7",
            "flash", "particle/flash",
            "sonic_boom", "particle/sonic_boom_7",
            "soul", "particle/soul_3",
            "sculk_soul", "particle/sculk_soul_3",
            "gust", "particle/gust_5",
            "bubble_pop", "particle/bubble_pop_2",
            "damage_heart", "particle/damage",
            "shriek", "particle/shriek",
            "vibration", "particle/vibration",
            "spark", "particle/spark_0"
    );

    private static final Map<String, String> MAP_SPRITES = mapOf(
            "mansion", "map/decorations/woodland_mansion",
            "monument", "map/decorations/ocean_monument",
            "trial_chambers", "map/decorations/trial_chambers",
            "village", "map/decorations/plains_village",
            "desert_village", "map/decorations/desert_village",
            "savanna_village", "map/decorations/savanna_village",
            "snowy_village", "map/decorations/snowy_village",
            "taiga_village", "map/decorations/taiga_village",
            "jungle_temple", "map/decorations/jungle_temple",
            "swamp_hut", "map/decorations/swamp_hut",
            "red_x", "map/decorations/red_x",
            "target_x", "map/decorations/target_x",
            "map_player", "map/decorations/player",
            "blue_marker", "map/decorations/blue_marker",
            "red_marker", "map/decorations/red_marker"
    );

    private static final Map<String, String> PAINTING_SPRITES = mapOf(
            "kebab", "painting/kebab",
            "aztec", "painting/aztec",
            "creebet", "painting/creebet",
            "skull_and_roses", "painting/skull_and_roses",
            "sunflowers", "painting/sunflowers",
            "pigscene", "painting/pigscene",
            "meditative", "painting/meditative",
            "humble", "painting/humble",
            "baroque", "painting/baroque",
            "donkey_kong", "painting/donkey_kong",
            "burning_skull", "painting/burning_skull",
            "bouquet", "painting/bouquet",
            "owlemons", "painting/owlemons",
            "prairie_ride", "painting/prairie_ride",
            "tides", "painting/tides",
            "lowmist", "painting/lowmist",
            "graham", "painting/graham",
            "wanderer", "painting/wanderer",
            "courbet", "painting/courbet",
            "wasteland", "painting/wasteland"
    );

    private static final Set<String> ALL_VANILLA_PAINTINGS = new HashSet<>(Arrays.asList(
            "alban", "aztec", "aztec2", "back", "backyard", "baroque", "bomb", "bouquet",
            "burning_skull", "bust", "cavebird", "changing", "cotan", "courbet", "creebet",
            "donkey_kong", "earth", "endboss", "fern", "fighters", "finding", "fire", "graham",
            "humble", "kebab", "lowmist", "match", "meditative", "orb", "owlemons", "passage",
            "pigscene", "plant", "pointer", "pond", "pool", "prairie_ride", "sea", "skeleton",
            "skull_and_roses", "stage", "sunflowers", "sunset", "tides", "unpacked", "void",
            "wanderer", "wasteland", "water", "wind", "wither"
    ));

    private static final Set<String> BANNER_COLORS = new HashSet<>(Arrays.asList(
            "white", "light_gray", "gray", "black", "brown", "red", "orange", "yellow",
            "lime", "green", "cyan", "light_blue", "blue", "purple", "magenta", "pink"
    ));

    private static final Set<String> WOOD_TYPES = new HashSet<>(Arrays.asList(
            "oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove",
            "cherry", "bamboo", "crimson", "warped", "pale_oak", "poplar"
    ));

    private static final Set<String> UNRENDERABLE_ITEMS = new HashSet<>(Arrays.asList(
            "shield", "player_head", "ender_chest"
    ));

    private static final Map<String, String> ITEM_SPRITE_OVERRIDES = mapOf(
            "crossbow", "item/crossbow_standby",
            "compass", "item/compass_16",
            "recovery_compass", "item/recovery_compass_16",
            "clock", "item/clock_00",
            "enchanted_golden_apple", "item/golden_apple",
            "debug_stick", "item/stick",
            "light", "item/light_15",
            "tipped_arrow", "item/arrow",
            "chain", "item/iron_chain"
    );

    private static final Set<String> ITEM_ATLAS_BLOCKS = new HashSet<>(Arrays.asList(
            "cake", "campfire", "soul_campfire", "lantern", "soul_lantern", "bell",
            "flower_pot", "hopper", "cauldron", "brewing_stand", "repeater", "comparator",
            "iron_chain", "bamboo", "sugar_cane", "kelp", "seagrass", "string", "wheat",
            "nether_wart", "sweet_berries", "glow_berries", "cocoa_beans", "carrot",
            "potato", "beetroot", "melon_seeds", "pumpkin_seeds", "torchflower_seeds",
            "pitcher_pod", "pink_petals", "leaf_litter", "wildflowers", "firefly_bush",
            "pointed_dripstone", "barrier", "structure_void", "redstone",
            "flower_banner_pattern", "turtle_egg", "sniffer_egg", "sea_pickle"
    ));

    private static final Map<String, String> BLOCK_SPRITE_OVERRIDES = mapOf(
            "grass_block", "block/grass_block_side",
            "mycelium", "block/mycelium_side",
            "podzol", "block/podzol_side",
            "crafting_table", "block/crafting_table_front",
            "furnace", "block/furnace_front",
            "blast_furnace", "block/blast_furnace_front",
            "smoker", "block/smoker_front",
            "tnt", "block/tnt_side",
            "pumpkin", "block/pumpkin_side",
            "melon", "block/melon_side",
            "hay_block", "block/hay_block_side",
            "barrel", "block/barrel_side",
            "beehive", "block/beehive_front",
            "bee_nest", "block/bee_nest_front",
            "chiseled_bookshelf", "block/chiseled_bookshelf_occupied",
            "lectern", "block/lectern_front",
            "jukebox", "block/jukebox_side",
            "dispenser", "block/dispenser_front",
            "dropper", "block/dropper_front",
            "observer", "block/observer_front",
            "piston", "block/piston_side",
            "sticky_piston", "block/piston_side",
            "cactus", "block/cactus_side",
            "bone_block", "block/bone_block_side",
            "ancient_debris", "block/ancient_debris_side",
            "smithing_table", "block/smithing_table_front",
            "fletching_table", "block/fletching_table_front",
            "cartography_table", "block/cartography_table_side1",
            "loom", "block/loom_front",
            "stonecutter", "block/stonecutter_side",
            "grindstone", "block/grindstone_side",
            "composter", "block/composter_side",
            "lodestone", "block/lodestone_side",
            "respawn_anchor", "block/respawn_anchor_side0",
            "dried_kelp_block", "block/dried_kelp_side",
            "basalt", "block/basalt_side",
            "polished_basalt", "block/polished_basalt_side",
            "crimson_nylium", "block/crimson_nylium_side",
            "warped_nylium", "block/warped_nylium_side",
            "sculk_catalyst", "block/sculk_catalyst_side",
            "sculk_shrieker", "block/sculk_shrieker_side",
            "sculk_sensor", "block/sculk_sensor_side",
            "crafter", "block/crafter_north",
            "trial_spawner", "block/trial_spawner_side_inactive",
            "vault", "block/vault_front_off",
            "sandstone", "block/sandstone",
            "red_sandstone", "block/red_sandstone",
            "quartz_block", "block/quartz_block_side",
            "smooth_quartz", "block/quartz_block_bottom",
            "purpur_block", "block/purpur_block",
            "azalea", "block/azalea_side",
            "flowering_azalea", "block/flowering_azalea_side",
            "command_block", "block/command_block_front",
            "chain_command_block", "block/chain_command_block_front",
            "repeating_command_block", "block/repeating_command_block_front",
            "chipped_anvil", "block/chipped_anvil_top",
            "damaged_anvil", "block/damaged_anvil_top",
            "daylight_detector", "block/daylight_detector_side",
            "dirt_path", "block/dirt_path_side",
            "dried_ghast", "block/dried_ghast_hydration_0_top",
            "enchanting_table", "block/enchanting_table_side",
            "end_portal_frame", "block/end_portal_frame_side",
            "honey_block", "block/honey_block_side",
            "jigsaw", "block/jigsaw_top",
            "large_fern", "block/large_fern_top",
            "lilac", "block/lilac_top",
            "magma_block", "block/magma",
            "mangrove_roots", "block/mangrove_roots_side",
            "muddy_mangrove_roots", "block/muddy_mangrove_roots_side",
            "ochre_froglight", "block/ochre_froglight_side",
            "pearlescent_froglight", "block/pearlescent_froglight_side",
            "verdant_froglight", "block/verdant_froglight_side",
            "peony", "block/peony_top",
            "rose_bush", "block/rose_bush_top",
            "purpur_pillar", "block/purpur_pillar",
            "quartz_pillar", "block/quartz_pillar",
            "reinforced_deepslate", "block/reinforced_deepslate_side",
            "scaffolding", "block/scaffolding_side",
            "shelf_mushroom", "block/shelf_mushroom_particle",
            "smooth_red_sandstone", "block/red_sandstone_top",
            "smooth_sandstone", "block/sandstone_top",
            "snow_block", "block/snow",
            "sunflower", "block/sunflower_front",
            "suspicious_gravel", "block/suspicious_gravel_0",
            "suspicious_sand", "block/suspicious_sand_0",
            "tall_grass", "block/tall_grass_top",
            "target", "block/target_side"
    );

    // Classic EvergreenChat emojis.yml text replacements (applied before sprite resolution)
    private static final Map<String, String> CLASSIC_EMOJIS = mapOf(
            ":3:", "\u00B3",
            ":soup:", "\uD83C\uDF5C",
            ":crab:", "\uD83E\uDD80",
            ":snail:", "\uD83D\uDC0C",
            ":gring:", "\uD83D\uDC0C",
            ":dino:", "\uD83E\uDD96",
            ":fish_og:", "\uD83D\uDC1F",
            ":dog_og:", "\uD83D\uDC15",
            ":beanut:", "\uD83D\uDC15",
            ":cat_og:", "\uD83D\uDC08",
            ":worm:", "\uD83E\uDEB1",
            ":dypel:", "\uD83D\uDC2C",
            ":bee_og:", "\uD83D\uDC1D",
            ":grg:", "\uD83D\uDC0C\uD83D\uDC0C",
            ":bird:", "\uD83D\uDC26",
            ":bug:", "\uD83D\uDC1B",
            ":c:", "\u00A9",
            ":pig_og:", "\uD83D\uDC16",
            ":flamingo:", "\uD83E\uDDA9",
            ":snake:", "\uD83D\uDC0D",
            ":dino2:", "\uD83E\uDD95",
            ":4:", "\u2074",
            ":5:", "\u2075",
            ":6:", "\u2076",
            ":7:", "\u2077",
            ":8:", "\u2078",
            ":9:", "\u2079",
            ":0:", "\u2070",
            ":rat:", "\uD83D\uDC00",
            ":goose:", "\uD83E\uDEBF",
            ":waverae:", "}(^w^)/",
            ":shrug:", "\u00AF\\_(\u30C4)_/\u00AF",
            ":bear:", "\u0295\u2022\u1D25\u2022\u0294",
            ":wave:", "( \uFF9F\u25E1\uFF9F)/",
            ":yay:", "\\ (\u2022\u25E1\u2022) /",
            ":what:", "\u0CA0_\u0CA0",
            ":tableflip:", "(\u256F\u00B0\u25A1\u00B0\uFF09\u256F\uFE35 \u253B\u2501\u253B",
            ":cheer:", "\u1559(^\u25BF^-\u1559)",
            ":sob:", "(\u2565\uFE4F\u2565)",
            ":flower:", "(\u273F\u25E0\u203F\u25E0)",
            ":uh:", "( \u02D8\uFE3F\u02D8 )",
            ":imposter:", "\u0D9E",
            ":hug:", "\u0669(\u02D8\u25E1\u02D8)\u06F6",
            ":hai:", "\uFF08\u3063^\u25BF^\uFF09",
            ":boop:", "(\u3063\u25D5\u203F\u25D5)\u3063 \u2665",
            ":ohno:", "(\u30FB_\u30FB\u30FE",
            ":ugh:", "(\uFE36\uFE3F\uFE36)",
            ":angy:", "(\u0E07\uFE3B'-'\uFE3C)\u0E07",
            ":skull_og:", "\u2620",
            ":tableback:", "\u252C\u2500\u252C\u30CE( \u00BA _ \u00BA\u30CE)",
            ":eyes:", "\u25D5\u25D5",
            ":eyesugly:", "\uD83D\uDC40",
            ":fire_og:", "&#DE8624\uD83D\uDD25&#DF9437\uD83D\uDD25&#E0A24A\uD83D\uDD25",
            ":2:", "\u00B2",
            ":1:", "\u00B9",
            ":tm:", "\u2122",
            ":cricket:", "\uD83E\uDD97",
            ":glorp:", "\uD83D\uDC7D",
            ":tree:", "\uD83C\uDF32",
            ":cookie_og:", "\uD83C\uDF6A"
    );

    private MinecraftSpriteResolver() {
    }

    /**
     * Expands classic EvergreenChat emojis.yml shortcodes (like :worm:, :tree:, <3, </3)
     * before tokenizing sprites.
     */
    public static String expandClassicEmojis(String input) {
        if (input == null || input.isEmpty()) return input;
        String s = input;
        if (s.contains("</3")) {
            s = s.replace("</3", "\uD83D\uDC94");
        }
        if (s.contains("<3")) {
            s = s.replace("<3", "\u2764");
        }
        if (s.contains("^2")) {
            s = s.replace("^2", "\u00B2");
        }
        if (s.contains("^1")) {
            s = s.replace("^1", "\u00B9");
        }
        if (s.indexOf(':') < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        int i = 0;
        int len = s.length();
        while (i < len) {
            if (s.charAt(i) == ':') {
                int end = s.indexOf(':', i + 1);
                if (end > i + 1 && end - i <= 20) {
                    String candidate = s.substring(i, end + 1);
                    String replacement = CLASSIC_EMOJIS.get(candidate.toLowerCase(Locale.ROOT));
                    if (replacement != null) {
                        sb.append(replacement);
                        i = end + 1;
                        continue;
                    }
                }
            }
            sb.append(s.charAt(i));
            i++;
        }
        return sb.toString();
    }

    public static boolean containsAnySprite(String text) {
        if (text == null || text.indexOf(':') < 0) return false;
        Matcher m = TOKEN_PATTERN.matcher(text);
        while (m.find()) {
            if (resolveSprite(m.group(1)) != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * Resolves a sprite token (the part inside :token:, without the colons) into a BufferedImage,
     * or null if not a valid Minecraft / EvergreenChat sprite.
     */
    public static BufferedImage resolveSprite(String rawToken) {
        if (rawToken == null || rawToken.isEmpty()) return null;

        String cacheKey = rawToken.toLowerCase(Locale.ROOT);
        BufferedImage cached = SPRITE_CACHE.get(cacheKey);
        if (cached != null) {
            return cached == MISSING ? null : cached;
        }

        BufferedImage img = loadSpriteUncached(rawToken);
        SPRITE_CACHE.put(cacheKey, img != null ? img : MISSING);
        return img;
    }

    private static BufferedImage loadSpriteUncached(String rawToken) {
        // 1. Explicit :head:<username>:
        if (rawToken.regionMatches(true, 0, "head:", 0, 5)) {
            String playerName = rawToken.substring(5);
            if (!playerName.matches("[A-Za-z0-9_]{3,16}")) return null;
            return fetchPlayerHead(playerName);
        }

        String rawLower = rawToken.toLowerCase(Locale.ROOT);
        String lower = SHORTCUTS.containsKey(rawLower) ? SHORTCUTS.get(rawLower)
                : INTERNAL_ALIASES.containsKey(rawLower) ? INTERNAL_ALIASES.get(rawLower)
                : rawLower;

        // 2. Mob face head textures
        String mobHash = ALL_MOB_HEADS.get(lower);
        if (mobHash != null) {
            return fetchSkinHead(mobHash);
        }

        // 3. Chest head fallback
        if (lower.equals("chest") || lower.equals("trapped_chest")) {
            return fetchPlayerHead("MHF_Chest");
        }

        // 4. Vanilla GUI HUD / UI icons
        String guiPath = HUD_GUI_SPRITES.get(lower);
        if (guiPath != null) {
            return fetchAssetTexture(guiPath, false);
        }

        // 5. Vanilla Status Effect icons
        String effectPath = EFFECT_SPRITES.get(lower);
        if (effectPath != null) {
            return fetchAssetTexture(effectPath, false);
        }

        // 6. Vanilla Particle sprites
        String particlePath = PARTICLE_SPRITES.get(lower);
        if (particlePath != null) {
            return fetchAssetTexture(particlePath, false);
        }

        // 7. Vanilla Map Decoration sprites
        String mapPath = MAP_SPRITES.get(lower);
        if (mapPath != null) {
            return fetchAssetTexture(mapPath, false);
        }

        // 8. Vanilla Paintings
        String paintingPath = PAINTING_SPRITES.get(lower);
        if (paintingPath != null) {
            return fetchAssetTexture(paintingPath, false);
        }
        if (lower.startsWith("painting_")) {
            String pName = lower.substring("painting_".length());
            if (ALL_VANILLA_PAINTINGS.contains(pName)) {
                return fetchAssetTexture("painting/" + pName, false);
            }
        }

        // 9. Vanilla items & blocks
        if (UNRENDERABLE_ITEMS.contains(lower)) {
            return null;
        }
        return resolveMaterialTexture(lower);
    }

    private static BufferedImage resolveMaterialTexture(String key) {
        if (key.startsWith("waxed_")) {
            key = key.substring("waxed_".length());
        }

        String itemOverride = ITEM_SPRITE_OVERRIDES.get(key);
        if (itemOverride != null) {
            return fetchAssetTexture(itemOverride, true);
        }

        if (key.endsWith("_banner")) {
            String color = key.substring(0, key.length() - "_banner".length());
            if (BANNER_COLORS.contains(color)) {
                return fetchAssetTexture("map/decorations/" + key, false);
            }
        }

        if (key.equals("glass_pane")) {
            return fetchAssetTexture("block/glass", true);
        }
        if (key.endsWith("_stained_glass_pane")) {
            String base = key.substring(0, key.length() - "_pane".length());
            return fetchAssetTexture("block/" + base, true);
        }

        if (key.endsWith("_carpet") && !key.equals("moss_carpet") && !key.equals("pale_moss_carpet")) {
            String color = key.substring(0, key.length() - "_carpet".length());
            if (BANNER_COLORS.contains(color)) {
                return fetchAssetTexture("block/" + color + "_wool", true);
            }
        }
        if (key.endsWith("_bed")) {
            String color = key.substring(0, key.length() - "_bed".length());
            if (BANNER_COLORS.contains(color)) {
                return fetchAssetTexture("block/" + color + "_wool", true);
            }
        }

        if (key.startsWith("infested_")) {
            key = key.substring("infested_".length());
        }
        if (key.endsWith("_wood")) {
            return fetchAssetTexture("block/" + key.substring(0, key.length() - "_wood".length()) + "_log", true);
        }
        if (key.endsWith("_hyphae")) {
            return fetchAssetTexture("block/" + key.substring(0, key.length() - "_hyphae".length()) + "_stem", true);
        }

        String derived = deriveMultipartBlockTexture(key);
        if (derived != null) {
            return fetchAssetTexture(derived, true);
        }

        String blockOverride = BLOCK_SPRITE_OVERRIDES.get(key);
        if (blockOverride != null) {
            return fetchAssetTexture(blockOverride, true);
        }

        boolean preferItem = ITEM_ATLAS_BLOCKS.contains(key)
                || (!key.equals("jack_o_lantern") && !key.equals("sea_lantern")
                && (key.endsWith("_door") || key.endsWith("_sign") || key.endsWith("_candle")
                || key.endsWith("_lantern") || key.endsWith("_chain")));

        if (preferItem) {
            BufferedImage img = fetchAssetTexture("item/" + key, true);
            if (img != null) return img;
            return fetchAssetTexture("block/" + key, true);
        }

        // Standard lookup: try item/ first (all tools, foods, ingots, dyes, etc.), then block/
        BufferedImage itemImg = fetchAssetTexture("item/" + key, true);
        if (itemImg != null) return itemImg;
        return fetchAssetTexture("block/" + key, true);
    }

    private static String deriveMultipartBlockTexture(String key) {
        String[] suffixes = {"_stairs", "_slab", "_fence_gate", "_fence", "_button", "_pressure_plate", "_wall"};
        String base = null;
        for (String suffix : suffixes) {
            if (key.endsWith(suffix)) {
                base = key.substring(0, key.length() - suffix.length());
                break;
            }
        }
        if (base == null || base.isEmpty()) return null;

        if (WOOD_TYPES.contains(base)) {
            return "block/" + base + "_planks";
        }
        if (base.equals("brick")) return "block/bricks";
        if (base.equals("nether_brick")) return "block/nether_bricks";
        if (base.equals("red_nether_brick")) return "block/red_nether_bricks";
        if (base.equals("end_stone_brick")) return "block/end_stone_bricks";
        if (base.equals("stone_brick")) return "block/stone_bricks";
        if (base.equals("mossy_stone_brick")) return "block/mossy_stone_bricks";
        if (base.equals("deepslate_brick")) return "block/deepslate_bricks";
        if (base.equals("deepslate_tile")) return "block/deepslate_tiles";
        if (base.equals("polished_blackstone_brick")) return "block/polished_blackstone_bricks";
        if (base.equals("mud_brick")) return "block/mud_bricks";
        if (base.equals("tuff_brick")) return "block/tuff_bricks";
        if (base.equals("resin_brick")) return "block/resin_bricks";
        if (base.equals("prismarine_brick")) return "block/prismarine_bricks";
        if (base.equals("quartz")) return "block/quartz_block_side";
        if (base.equals("smooth_quartz")) return "block/quartz_block_bottom";
        if (base.equals("purpur")) return "block/purpur_block";
        if (base.equals("bamboo_mosaic")) return "block/bamboo_mosaic";
        if (base.equals("heavy_weighted")) return "block/iron_block";
        if (base.equals("light_weighted")) return "block/gold_block";
        if (base.equals("smooth_sandstone")) return "block/sandstone_top";
        if (base.equals("smooth_red_sandstone")) return "block/red_sandstone_top";

        String override = BLOCK_SPRITE_OVERRIDES.get(base);
        return override != null ? override : "block/" + base;
    }

    private static BufferedImage fetchAssetTexture(String texturePath, boolean cropStrip) {
        BufferedImage img = fetchImageUrl(ASSET_BASE + texturePath + ".png");
        if (img == null) {
            img = fetchImageUrl(ASSET_FALLBACK + texturePath + ".png");
        }
        if (img == null) return null;
        if (cropStrip && img.getHeight() > img.getWidth() && img.getWidth() > 0 && img.getHeight() % img.getWidth() == 0) {
            return img.getSubimage(0, 0, img.getWidth(), img.getWidth());
        }
        return img;
    }

    private static BufferedImage fetchSkinHead(String textureHash) {
        BufferedImage skin = fetchImageUrl("https://textures.minecraft.net/texture/" + textureHash);
        if (skin == null || skin.getWidth() < 16 || skin.getHeight() < 16) {
            return null;
        }
        BufferedImage head = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = head.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        // Base face (8, 8, 8x8)
        g.drawImage(skin, 0, 0, 8, 8, 8, 8, 16, 16, null);
        // Hat / overlay layer (40, 8, 8x8)
        if (skin.getWidth() >= 48 && skin.getHeight() >= 16) {
            g.drawImage(skin, 0, 0, 8, 8, 40, 8, 48, 16, null);
        }
        g.dispose();
        return head;
    }

    private static BufferedImage fetchPlayerHead(String username) {
        BufferedImage img = fetchImageUrl("https://mc-heads.net/avatar/" + username + "/32");
        if (img != null) return img;
        return fetchImageUrl("https://minotar.net/helm/" + username + "/32.png");
    }

    private static BufferedImage fetchImageUrl(String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(3000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "SpotBot-TagRenderer");
            if (conn.getResponseCode() == 200) {
                try (InputStream is = conn.getInputStream()) {
                    return ImageIO.read(is);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        return null;
    }

    private static Map<String, String> mapOf(String... kv) {
        Map<String, String> m = new HashMap<>();
        putAll(m, kv);
        return Collections.unmodifiableMap(m);
    }

    private static void putAll(Map<String, String> m, String... kv) {
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
    }
}
