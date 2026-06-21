

package scripts;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.MusicPlayerPluginImpl;
import com.fs.starfarer.api.util.Misc;
import lunalib.lunaSettings.LunaSettings;
import org.apache.log4j.Logger;
import com.fs.starfarer.api.impl.campaign.tutorial.TutorialMissionIntel;

import java.util.*;

@SuppressWarnings("unused")
public class MusicSwitcherPlugin extends MusicPlayerPluginImpl
{

    private static final String PREFIX_CUSTOM = "Custom_";
    private static final String PREFIX_ALL = "All_";

    private long   lastFrame  = -1L;
    private Object lastToken  = null;
    private Object lastParam  = null;
    private String lastId     = null;

    // Stable RNG: produces a single boolean per 60-second window
    // so that "Both" randomization doesn't alternate rapidly within a second
    private final Object musicLock = new Object();
    private long lastRngSeed = -1L;
    private boolean lastRngResult = false;
    private boolean rngBoolean()
    {
        synchronized (musicLock) {
            long currentSeed = System.currentTimeMillis() / 60000L; // 60-second window
            if (currentSeed != lastRngSeed) {
                lastRngSeed = currentSeed;
                lastRngResult = new Random(currentSeed).nextBoolean();
            }
            return lastRngResult;
        }
    }

    private enum MusicOption
    {
        CUSTOM("Custom"), BOTH("Both"), VANILLA("Vanilla"), FACTION_SPECIFIC("Faction Specific"), GENERIC_COMBAT("Generic Combat Music"), FACTION_GENERIC_SHUFFLE("Faction + Generic Shuffle"), ENTIRE_SAMPLE("Entire Sample Playlist");
        private final String id;
        MusicOption(String id) {this.id = id;}
        static MusicOption of(String raw)
        {
            if (raw == null || raw.trim().isEmpty()) return VANILLA;
            for (MusicOption o : values()) if (o.id.equals(raw)) return o;
            return VANILLA;
        }
    }

    // Read settings directly from LunaLib each time (no cache)
    private String getSetting(String key)
    {
        return Optional.ofNullable(LunaSettings.getString("Music_Switcher", key)).orElse("Vanilla");
    }

    private static final Logger LOG = Global.getLogger(MusicSwitcherPlugin.class);
    // Lazy logging flag: static initializer may run before LunaLib loads settings
    private static boolean masterLoggingCached = false;
    private static boolean masterLoggingValue = false;
    private static boolean isMasterLogging()
    {
        if (!masterLoggingCached) {
            masterLoggingCached = true;
            masterLoggingValue = "YES".equalsIgnoreCase(
                    LunaSettings.getString("Music_Switcher", "Log_Enabled"));
        }
        return masterLoggingValue;
    }

    private static final Map<String, String> DEFAULT_CUSTOM_MUSIC_MAP;
    static
    {
        DEFAULT_CUSTOM_MUSIC_MAP = Map.of("Custom_market_neutral", "Custom_music_default_market_neutral", "Custom_market_hostile", "Custom_music_default_market_hostile", "Custom_market_friendly", "Custom_music_default_market_friendly", "Custom_encounter_neutral", "Custom_music_default_encounter_neutral", "Custom_encounter_hostile", "Custom_music_default_encounter_hostile", "Custom_encounter_friendly", "Custom_music_default_encounter_friendly");
    }

    private static final Map<String, String> FACTION_ALIAS;
    // These only combines names for option choices, so the user needs to select fewer options in lunaoptions. Does not actually change faction names for calling,
    static
    {

        FACTION_ALIAS = Map.ofEntries(Map.entry("knights_of_ludd", "luddic_church"), Map.entry("lions_guard", "sindrian_diktat"), Map.entry("remnant", "redacted"), Map.entry("omega", "redacted"), Map.entry("dweller", "redacted"), Map.entry("threat", "redacted"), Map.entry("player", "player"), Map.entry("hegemony", "hegemony"), Map.entry("luddic_path", "luddic_path"), Map.entry("luddic_church", "luddic_church"), Map.entry("sindrian_diktat", "sindrian_diktat"), Map.entry("persean", "persean"), Map.entry("pirates", "pirates"), Map.entry("tritachyon", "tritachyon"), Map.entry("independent", "default"), Map.entry("derelict", "default"), Map.entry("scavengers", "default"), Map.entry("neutral", "default"), Map.entry("sleeper", "default"), Map.entry("poor", "default"));
    }

    private String canonicalFactionId(String id)
    {
        return FACTION_ALIAS.getOrDefault(id, "other_faction");
    }

    // Music IDs set via $musicSetId that have Custom_ versions in sounds.json
    private static final Set<String> MUSIC_IDS_WITH_CUSTOM = Set.of(
        "music_campaign_alpha_site"
    );
    private boolean hasCustomVersion(String musicSetId) {
        return MUSIC_IDS_WITH_CUSTOM.contains(musicSetId);
    }

    private static final Map<String, String> stringTokens = new HashMap<>();

    @Override
    public String getMusicSetIdForCampaignStateToken(Object token, Object param)
    {
        long now = Global.getSector().getClock().getTimestamp();
        if (now == lastFrame && Objects.equals(token, lastToken) && Objects.equals(param, lastParam))
            return lastId;

        lastFrame = now;
        lastToken = token;
        lastParam = param;
        lastId    = super.getMusicSetIdForCampaignStateToken(token, param); // your whole logic runs here
        return lastId;
    }


    @Override
    public Object getStateTokenForCampaignLocation()
    {
        CampaignFleetAPI playerFleet = Global.getSector().getPlayerFleet();
        if (playerFleet == null) return CAMPAIGN_HYPERSPACE;

        if (playerFleet.getContainingLocation() instanceof StarSystemAPI system)
        {
            String musicSetId = system.getMemoryWithoutUpdate().getString(MUSIC_SET_MEM_KEY_MISSION);
            if (musicSetId != null)
            {
                return getToken(SYSTEM_MUSIC_PREFIX + musicSetId);
            }

            musicSetId = system.getMemoryWithoutUpdate().getString(MUSIC_SET_MEM_KEY);
            if (musicSetId != null)
            {
                return getToken(SYSTEM_MUSIC_PREFIX + musicSetId);
            }

            return CAMPAIGN_SYSTEM;
        }

        return CAMPAIGN_HYPERSPACE;
    }

    @Override
    public float getMusicSetVolumeForCampaignStateToken(Object token, Object param)
    {
        if (token == CAMPAIGN_HYPERSPACE)
        {
            CampaignFleetAPI pf = Global.getSector().getPlayerFleet();
            if (pf == null) return 1f;

            float depth = Misc.getAbyssalDepth(pf.getLocationInHyperspace());
            float vol = 1f - depth;
            if (vol > 1f) vol = 1f;
            if (vol < 0f) vol = 0f;

            return vol;
        }

        return 1f;
    }

    public static Object getToken(String str) {
        if (!stringTokens.containsKey(str)) {
            stringTokens.put(str, str);
        }
        return stringTokens.get(str);
    }

    // Combat music cache: compute once per combat encounter to prevent
    // rapid music ID changes that cause AL error 40964
    private CombatEngineAPI lastCombatEngine = null;
    private String lastCombatId = null;

    @Override
    public String getMusicSetIdForCombat(CombatEngineAPI engine)
    {
        if (engine == lastCombatEngine && lastCombatId != null)
            return lastCombatId;

        lastCombatEngine = engine;
        lastCombatId = computeCombatMusicId(engine);
        return lastCombatId;
    }

    private String computeCombatMusicId(CombatEngineAPI engine)
    {
        if (engine == null || engine.getContext() == null)
        {
            if (isMasterLogging()) LOG.info("Combat context is null (arcade/simulation mode)");
            return FactionlessCombat();

        }// early frames null prevention
        CampaignFleetAPI otherFleet = engine.getContext().getOtherFleet();
        if (otherFleet == null)
        {
            if (isMasterLogging()) LOG.info("No opponent fleet (arcade/simulation mode)");
            return FactionlessCombat();
        }

        if (otherFleet.getMemoryWithoutUpdate().contains(COMBAT_MUSIC_SET_MEM_KEY))
        {
            return otherFleet.getMemoryWithoutUpdate().getString(COMBAT_MUSIC_SET_MEM_KEY);
        }

        FactionAPI otherFaction = otherFleet.getFaction();
        String factionId = otherFaction != null ? otherFaction.getId() : "none";
        MusicOption option = (otherFaction != null) ? MusicOption.of(getSetting(canonicalFactionId(factionId) + "_combat_Music")) : MusicOption.VANILLA;
        if (otherFaction != null)
        {
            String factionSet = otherFaction.getMusicMap().get(COMBAT_MUSIC_SET_FACTION_KEY);
            if (factionSet != null && option == MusicOption.VANILLA)
            {
                return factionSet;
            }
        }


        if (isMasterLogging())
            LOG.info(String.format("Combat music check for faction '%s'. Option: '%s'", factionId, option.id));

        switch (option)
        {
            case GENERIC_COMBAT:
                return PREFIX_CUSTOM + "music_combat"; // Music Switcher's generic combat music
            case ENTIRE_SAMPLE:
                return PREFIX_ALL + "music_combat"; // Music Switcher's "all samples" combat music
            case FACTION_SPECIFIC:
                return safeGetMusic(otherFaction, "Combat", PREFIX_CUSTOM + "music_combat", option);
            case FACTION_GENERIC_SHUFFLE:
                if (rngBoolean()) return PREFIX_CUSTOM + "music_combat";
                else return safeGetMusic(otherFaction, "Combat", PREFIX_CUSTOM + "music_combat", option);
            case VANILLA:
            default:
                return super.getMusicSetIdForCombat(engine);
        }
    }

    private String FactionlessCombat()
    {
        MusicOption option = MusicOption.of(getSetting("default_combat_Music"));
        return switch (option)
        {
            case GENERIC_COMBAT, FACTION_SPECIFIC -> PREFIX_CUSTOM + "music_combat";
            case ENTIRE_SAMPLE -> PREFIX_ALL + "music_combat";
            case FACTION_GENERIC_SHUFFLE ->
            {
                if (rngBoolean()) yield PREFIX_ALL + "music_combat";
                yield PREFIX_CUSTOM + "music_combat";
            }
            default -> "music_combat";
        };
    }

    @Override
    public String getMusicSetIdForTitle()
    {
        String result = transform("music_title", MusicOption.of(getSetting("Menu_Music")), PREFIX_CUSTOM);
        if (isMasterLogging()) LOG.info("Title music: " + result);
        return result;
    }

    @Override
    protected String getHyperspaceMusicSetId()
    {
        String result = transform("music_campaign_hyperspace", MusicOption.of(getSetting("Exploration_Music")), PREFIX_CUSTOM);
        if (isMasterLogging()) LOG.info("Hyperspace music: " + result);
        return result;
    }

    @Override
    protected String getPlanetSurveyMusicSetId(Object param)
    {
        SectorEntityToken token = null;
        if (param instanceof SectorEntityToken)
        {
            token = (SectorEntityToken) param;
        }
        else if (param instanceof MarketAPI)
        {
            token = ((MarketAPI) param).getPlanetEntity();
        }
        if (token != null)
        {
            String musicSetId = token.getMemoryWithoutUpdate().getString(MUSIC_SET_MEM_KEY_MISSION);
            if (musicSetId != null) return musicSetId;
            musicSetId = token.getMemoryWithoutUpdate().getString(MUSIC_SET_MEM_KEY);
            if (musicSetId != null) return musicSetId;
        }

        String result = transform("music_survey_and_scavenge", MusicOption.of(getSetting("Exploration_Music")), PREFIX_CUSTOM);
        if (isMasterLogging()) LOG.info("Survey music: " + result);
        return result;
    }

    @Override
    protected String getStarSystemMusicSetId()
    {
        CampaignFleetAPI playerFleet = Global.getSector().getPlayerFleet();
        if (playerFleet != null && playerFleet.getContainingLocation() instanceof StarSystemAPI sys)
        {

            String musicSetId = sys.getMemoryWithoutUpdate().getString(MUSIC_SET_MEM_KEY_MISSION);
            if (musicSetId != null) {
                if (hasCustomVersion(musicSetId))
                    return transform(musicSetId, MusicOption.of(getSetting("Exploration_Music")), PREFIX_CUSTOM);
                return musicSetId;
            }
            musicSetId = sys.getMemoryWithoutUpdate().getString(MUSIC_SET_MEM_KEY);
            if (musicSetId != null) {
                if (hasCustomVersion(musicSetId))
                    return transform(musicSetId, MusicOption.of(getSetting("Exploration_Music")), PREFIX_CUSTOM);
                return musicSetId;
            }

            if (sys.hasTag(Tags.SYSTEM_ABYSSAL))
            {
                String result = transform("music_campaign_abyssal", MusicOption.of(getSetting("Abyss_Music")), PREFIX_CUSTOM);
                if (isMasterLogging()) LOG.info("Abyssal Star System Music: " + result);
                return result;
            }

            if (sys.hasTag(Tags.THEME_CORE) || !Misc.getMarketsInLocation(sys, Factions.PLAYER).isEmpty())
            {
                String result = transform("music_campaign", MusicOption.of(getSetting("Campaign_Music")), PREFIX_CUSTOM);
                if (isMasterLogging()) LOG.info("Core Star System Music: " + result);
                return result;
            }
        }
        String result = transform("music_campaign_non_core", MusicOption.of(getSetting("Campaign_Music")), PREFIX_CUSTOM);
        if (isMasterLogging()) LOG.info("Non Core Star System Music: " + result);
        return result;
    }

    @Override
    protected String getEncounterMusicSetId(Object param)
    {

        String fallback = super.getEncounterMusicSetId(param);
        if (!(param instanceof SectorEntityToken token))  return fallback;


        String musicSetId = token.getMemoryWithoutUpdate().getString(MUSIC_SET_MEM_KEY_MISSION);
        if (isMasterLogging()) LOG.info("Memory key returning: " + musicSetId);
        if (musicSetId != null) return musicSetId;
        musicSetId = token.getMemoryWithoutUpdate().getString(MUSIC_SET_MEM_KEY);
        if (isMasterLogging()) LOG.info("Memory key returning: " + musicSetId);
        if (musicSetId != null) return musicSetId;

        // Entity type checks FIRST (before tag checks) to match vanilla ordering
        String type = token.getCustomEntityType();
        if (Entities.ABYSSAL_LIGHT.equals(type) || Entities.WRECK.equals(type) || token.hasTag(Tags.GATE))
            return transform("music_encounter_neutral", MusicOption.of(getSetting("Exploration_Music")), PREFIX_CUSTOM);

        if (Entities.CORONAL_TAP.equals(type)) {
            return transform(MUSIC_ENCOUNTER_MYSTERIOUS_AGGRO, MusicOption.of(getSetting("Exploration_Music")), PREFIX_CUSTOM);
        }
        if (Entities.DERELICT_GATEHAULER.equals(type)) {
            return transform(MUSIC_ENCOUNTER_MYSTERIOUS_NON_AGGRESSIVE, MusicOption.of(getSetting("Exploration_Music")), PREFIX_CUSTOM);
        }
        if (Entities.DEBRIS_FIELD_SHARED.equals(type)) {
            return transform("music_survey_and_scavenge", MusicOption.of(getSetting("Exploration_Music")), PREFIX_CUSTOM);
        }

        // Tag checks AFTER entity type checks
        if (token.hasTag(Tags.OBJECTIVE))return transform(MUSIC_ENCOUNTER_NEUTRAL,MusicOption.of(getSetting("Exploration_Music")),PREFIX_CUSTOM);

        if (token.hasTag(Tags.SALVAGEABLE))
        {
            if (token.getMemoryWithoutUpdate() != null && token.getMemoryWithoutUpdate().getBoolean("$hasDefenders"))
            {
                if (token.getMemoryWithoutUpdate().getBoolean("$limboMiningStation") ||
                        token.getMemoryWithoutUpdate().getBoolean("$limboWormholeCache"))
                {
                    return transform(MUSIC_ENCOUNTER_MYSTERIOUS_AGGRO, MusicOption.of(getSetting("Exploration_Music")), PREFIX_CUSTOM);
                }
                return transform(MUSIC_ENCOUNTER_NEUTRAL, MusicOption.of(getSetting("Exploration_Music")), PREFIX_CUSTOM);
            }
            return transform("music_survey_and_scavenge", MusicOption.of(getSetting("Exploration_Music")), PREFIX_CUSTOM);
        }

        if (token.hasTag(Tags.SALVAGE_MUSIC))
        {
            return transform("music_survey_and_scavenge", MusicOption.of(getSetting("Exploration_Music")), PREFIX_CUSTOM);
        }


        FactionAPI faction = token.getFaction();
        if (faction == null) return fallback;

        String fid = canonicalFactionId(faction.getId());
        MusicOption opt = MusicOption.of(getSetting(fid + "_Music"));
        String encounterType = determineEncounterType(token, faction);

        if (opt == MusicOption.VANILLA) return fallback;

        String result = safeGetMusic(faction, encounterType, fallback, opt);
        if (isMasterLogging()) LOG.info("gave encounter type: " + encounterType + " and got back " + result);
        if (result == null) {result = fallback;}
        return result;
    }

    @Override
    protected String getMarketMusicSetId(Object param)
    {
        String fallback = super.getMarketMusicSetId(param);
        if (!(param instanceof MarketAPI market)) return fallback;

        String musicSetId = market.getMemoryWithoutUpdate().getString(MUSIC_SET_MEM_KEY_MISSION);
        if (isMasterLogging()) LOG.info("Memory key: " + musicSetId);
        if (musicSetId != null) return musicSetId;
        musicSetId = market.getMemoryWithoutUpdate().getString(MUSIC_SET_MEM_KEY);
        if (isMasterLogging()) LOG.info("Memory key: " + musicSetId);
        if (musicSetId != null) return musicSetId;

        if (market.getPrimaryEntity() != null && "station_galatia_academy".equals(market.getPrimaryEntity().getId()))
        {
            if (TutorialMissionIntel.isTutorialInProgress()) return MUSIC_ENCOUNTER_MYSTERIOUS_AGGRO;

            MusicOption option = MusicOption.of(getSetting("Galatia_Academy_Music"));
            return transform(MUSIC_GALATIA_ACADEMY, option, PREFIX_CUSTOM);
        }

        if (market.getPrimaryEntity() != null && market.getPrimaryEntity().getMemoryWithoutUpdate().getBoolean("$abandonedStation"))
            return getPlanetSurveyMusicSetId(param);

        FactionAPI faction = market.getFaction();
        if (faction == null) return fallback;

        String marketType = determineMarketType(faction);
        String fid = canonicalFactionId(faction.getId());
        MusicOption opt = MusicOption.of(getSetting(fid + "_Music"));

        if (opt == MusicOption.VANILLA) return fallback;

        String result = safeGetMusic(faction, marketType, fallback, opt);
        if (isMasterLogging()) LOG.info("gave market type: " + marketType + " and got back " + result);
        if (result == null) return fallback;
        return result;
    }

    @SuppressWarnings("SameParameterValue")
    private String transform(String baseId, MusicOption opt, String prefix)
    {
        return switch (opt)
        {
            case CUSTOM -> prefix + baseId;
            case BOTH -> rngBoolean() ? prefix + baseId : baseId;
            default -> baseId;
        };
    }

    private String determineEncounterType(SectorEntityToken token, FactionAPI faction)
    {
        CampaignFleetAPI playerFleet = Global.getSector().getPlayerFleet();
        boolean hostile = false;
        boolean knows = false;

        if (token instanceof CampaignFleetAPI f)
        {
            if (f.getAI() instanceof ModularFleetAIAPI ai)
            {
                if (playerFleet != null)
                {
                    hostile = ai.isHostileTo(playerFleet);
                }
            }
            knows = f.knowsWhoPlayerIs();
        }

        if (faction.isAtWorst(Factions.PLAYER, RepLevel.FAVORABLE) && knows && !hostile) return "encounter_friendly";
        else if ((faction.isAtBest(Factions.PLAYER, RepLevel.SUSPICIOUS) && knows) || hostile)
            return "encounter_hostile";
        else return "encounter_neutral";
    }

    private String determineMarketType(FactionAPI faction)
    {
        if (faction.isAtWorst(Factions.PLAYER, RepLevel.FAVORABLE)) return "market_friendly";
        else if (faction.isAtBest(Factions.PLAYER, RepLevel.SUSPICIOUS)) return "market_hostile";
        else return "market_neutral";
    }

    private String safeGetMusic(FactionAPI faction, String type, String fallback, MusicOption option)
    {
        if (faction == null)
        {
            if (isMasterLogging()) LOG.info("Faction is null, returning fallback: " + fallback);
            return fallback;
        }
        Map<String, String> map = faction.getMusicMap();
        if (map == null)
        {
            if (isMasterLogging()) LOG.info("Faction music map is null, returning fallback: " + fallback);
            return fallback;
        }

        if (isMasterLogging())
            LOG.info(String.format("Faction: %s, Type: '%s', Option: %s", faction.getId(), type, option.id));

        boolean wantCustom = (option == MusicOption.CUSTOM || option == MusicOption.FACTION_SPECIFIC);
        // FACTION_GENERIC_SHUFFLE: shuffle is handled at the caller level (getMusicSetIdForCombat),
        // so always want custom here; only BOTH needs randomization
        if (option == MusicOption.BOTH) wantCustom = rngBoolean();

        String key = wantCustom ? (PREFIX_CUSTOM + type) : type;
        String result = map.get(key);
        if (wantCustom && result == null)
        {
            result = DEFAULT_CUSTOM_MUSIC_MAP.get(PREFIX_CUSTOM + type);
            if (result == null) result = map.get(type);
        }
        if (result == null) result = fallback;

        return result;
    }
}
