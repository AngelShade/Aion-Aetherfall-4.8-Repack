package com.aionemu.gameserver.services.playerbot;

import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;

import jakarta.xml.bind.JAXBContext;

import com.aionemu.gameserver.controllers.attack.AggroList;
import com.aionemu.gameserver.controllers.effect.EffectController;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.dataholders.SkillData;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.VisibleObject;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.stats.container.NpcLifeStats;
import com.aionemu.gameserver.model.templates.BoundRadius;
import com.aionemu.gameserver.model.templates.npc.NpcTemplate;
import com.aionemu.gameserver.services.playerbot.PlayerBotHazards.Area;
import com.aionemu.gameserver.services.playerbot.PlayerBotHazards.Shape;
import com.aionemu.gameserver.services.playerbot.PlayerBotNavigation.Point;
import com.aionemu.gameserver.services.playerbot.PlayerBotRules.Role;
import com.aionemu.gameserver.skillengine.effect.DispelNpcBuffEffect;
import com.aionemu.gameserver.skillengine.effect.Effects;
import com.aionemu.gameserver.skillengine.effect.HostileUpEffect;
import com.aionemu.gameserver.skillengine.effect.SpellAttackEffect;
import com.aionemu.gameserver.skillengine.model.Skill;
import com.aionemu.gameserver.skillengine.model.SkillTemplate;
import com.aionemu.gameserver.skillengine.properties.Properties;
import com.aionemu.gameserver.skillengine.properties.TargetRangeAttribute;
import com.aionemu.gameserver.world.WorldMapInstance;
import com.aionemu.gameserver.world.knownlist.KnownList;

/** Contract tests for the 4 flagship Lv 65 endgame encounter adapters grounded in live skill_templates.xml. */
public final class PlayerBotEndgameEncountersCheck {

	private static int checks;
	private static sun.misc.Unsafe unsafe;

	private static void check(boolean value, String message) {
		checks++;
		if (!value) throw new AssertionError("FAIL: " + message);
	}

	private static final class FakeEffects extends EffectController {
		final Set<Integer> buffs = new HashSet<>();
		FakeEffects() { super(null); }
		@Override public boolean hasAbnormalEffect(int skillId) { return buffs.contains(skillId); }
	}

	private static final class FakeAggro extends AggroList {
		final Set<Creature> hating = new HashSet<>();
		FakeAggro() { super(null); }
		@Override public boolean isHating(Creature creature) { return hating.contains(creature); }
	}

	private static final class FakeLifeStats extends NpcLifeStats {
		int hp;
		FakeLifeStats(int hp) { super(null); this.hp = hp; }
		@Override public int getCurrentHp() { return hp; }
	}

	private static final class FakeKnownList extends KnownList {
		List<Npc> npcs = List.of();
		FakeKnownList() { super(null); }
		@Override public void forEachNpc(Consumer<Npc> consumer) { for (Npc n : npcs) consumer.accept(n); }
		@Override public boolean sees(VisibleObject object) { return object instanceof Npc n && npcs.contains(n); }
	}

	private static final class FakeNpcKnownList extends KnownList {
		List<Npc> npcs = List.of();
		FakeNpcKnownList() { super(null); }
		@Override public void forEachNpc(Consumer<Npc> consumer) { for (Npc n : npcs) consumer.accept(n); }
	}

	private static final class FakePlayer extends Player {
		int worldId;
		WorldMapInstance instance;
		float x, y, z;
		FakeKnownList known;
		FakePlayer() { super(null, null); }
		@Override public int getWorldId() { return worldId; }
		@Override public int getInstanceId() { return 1; }
		@Override public WorldMapInstance getWorldMapInstance() { return instance; }
		@Override public float getX() { return x; }
		@Override public float getY() { return y; }
		@Override public float getZ() { return z; }
		@Override public boolean isDead() { return false; }
		@Override public boolean canSee(VisibleObject o) { return true; }
		@Override public KnownList getKnownList() { return known; }
		@Override public com.aionemu.gameserver.model.gameobjects.Summon getSummon() { return null; }
	}

	private static final class FakeNpc extends Npc {
		int objId, npcId, worldId, instanceId = 1;
		float x, y, z;
		byte heading;
		boolean dead, spawned = true;
		String aiName = "aggressive";
		WorldMapInstance instance;
		FakeEffects effects;
		FakeAggro aggro;
		FakeLifeStats life;
		FakeNpcKnownList known;
		Skill casting;
		NpcTemplate template;
		FakeNpc() { super(null, null, null); }
		@Override public int getObjectId() { return objId; }
		@Override public int getNpcId() { return npcId; }
		@Override public int getWorldId() { return worldId; }
		@Override public int getInstanceId() { return instanceId; }
		@Override public WorldMapInstance getWorldMapInstance() { return instance; }
		@Override public float getX() { return x; }
		@Override public float getY() { return y; }
		@Override public float getZ() { return z; }
		@Override public byte getHeading() { return heading; }
		@Override public boolean isDead() { return dead; }
		@Override public boolean isSpawned() { return spawned; }
		@Override public NpcTemplate getObjectTemplate() { return template; }
		@Override public FakeEffects getEffectController() { return effects; }
		@Override public FakeLifeStats getLifeStats() { return life; }
		@Override public KnownList getKnownList() { return known; }
		@Override public com.aionemu.gameserver.ai.NpcAI getAi() {
			return new com.aionemu.gameserver.ai.NpcAI(this) {
				@Override public String getName() { return aiName; }
			};
		}
		@Override public Skill getCastingSkill() { return casting; }
		@Override public Creature getMaster() { return this; }
		@Override public boolean isEnemy(Creature c) { return true; }
		@Override public boolean canSee(VisibleObject o) { return true; }
		@Override public boolean isInVisualState(com.aionemu.gameserver.model.gameobjects.state.CreatureVisualState s) { return false; }
	}

	private static FakeNpc npc(int objId, int npcId, int worldId, WorldMapInstance inst, float x, float y, float z, int hp, String ai) throws Exception {
		FakeNpc n = (FakeNpc) unsafe.allocateInstance(FakeNpc.class);
		n.objId = objId;
		n.npcId = npcId;
		n.worldId = worldId;
		n.instance = inst;
		n.x = x; n.y = y; n.z = z;
		n.aiName = ai;
		n.effects = (FakeEffects) unsafe.allocateInstance(FakeEffects.class);
		// FakeEffects was allocated via Unsafe, so initialize fields directly.
		var buffsField = FakeEffects.class.getDeclaredField("buffs");
		buffsField.setAccessible(true);
		buffsField.set(n.effects, new HashSet<Integer>());
		n.aggro = (FakeAggro) unsafe.allocateInstance(FakeAggro.class);
		var hatingField = FakeAggro.class.getDeclaredField("hating");
		hatingField.setAccessible(true);
		hatingField.set(n.aggro, new HashSet<Creature>());
		setField(Creature.class, n, "aggroList", n.aggro);
		n.life = (FakeLifeStats) unsafe.allocateInstance(FakeLifeStats.class);
		n.life.hp = hp;
		n.known = (FakeNpcKnownList) unsafe.allocateInstance(FakeNpcKnownList.class);
		n.known.npcs = List.of();
		n.spawned = true;
		n.instanceId = 1;
		n.template = new NpcTemplate() {
			@Override public String getAiName() { return ai; }
			@Override public BoundRadius getBoundRadius() { return BoundRadius.DEFAULT; }
			@Override public boolean isClientVisible() { return true; }
		};
		return n;
	}

	private static FakePlayer player(int worldId, WorldMapInstance inst, float x, float y, float z, List<Npc> knownNpcs) throws Exception {
		FakePlayer p = (FakePlayer) unsafe.allocateInstance(FakePlayer.class);
		p.worldId = worldId;
		p.instance = inst;
		p.x = x; p.y = y; p.z = z;
		p.known = (FakeKnownList) unsafe.allocateInstance(FakeKnownList.class);
		p.known.npcs = knownNpcs;
		return p;
	}

	private static Skill castingSkill(SkillTemplate template) throws Exception {
		Skill s = (Skill) unsafe.allocateInstance(Skill.class);
		var field = Skill.class.getDeclaredField("skillTemplate");
		field.setAccessible(true);
		field.set(s, template);
		return s;
	}

	private static SkillTemplate skill(int id, Class<?> effectClass, com.aionemu.gameserver.skillengine.effect.EffectType effectType) throws Exception {
		SkillTemplate st = (SkillTemplate) unsafe.allocateInstance(SkillTemplate.class);
		setField(SkillTemplate.class, st, "skillId", id);
		Properties props = (Properties) unsafe.allocateInstance(Properties.class);
		setField(Properties.class, props, "targetType", TargetRangeAttribute.ONLYONE);
		setField(SkillTemplate.class, st, "properties", props);
		Effects effects = (Effects) unsafe.allocateInstance(Effects.class);
		Object eff = unsafe.allocateInstance(effectClass);
		setField(Effects.class, effects, "effects", List.of(eff));
		setField(Effects.class, effects, "effectTypes", EnumSet.of(effectType));
		setField(SkillTemplate.class, st, "effects", effects);
		return st;
	}

	private static void setField(Class<?> cls, Object target, String name, Object value) throws Exception {
		var f = cls.getDeclaredField(name);
		f.setAccessible(true);
		f.set(target, value);
	}

	private static WorldMapInstance inst() throws Exception {
		return (WorldMapInstance) unsafe.allocateInstance(com.aionemu.gameserver.world.WorldMap3DInstance.class);
	}

	public static void main(String[] args) throws Exception {
		var uf = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
		uf.setAccessible(true);
		unsafe = (sun.misc.Unsafe) uf.get(null);

		var production = (SkillData) JAXBContext.newInstance(SkillData.class).createUnmarshaller().unmarshal(
			Path.of("game-server/data/static_data/skills/skill_templates.xml").toFile());
		var taunt = skill(90001, HostileUpEffect.class, com.aionemu.gameserver.skillengine.effect.EffectType.HOSTILEUP);
		var dispel = skill(90002, DispelNpcBuffEffect.class, com.aionemu.gameserver.skillengine.effect.EffectType.DISPELNPCBUFF);
		var dmg = skill(90003, SpellAttackEffect.class, com.aionemu.gameserver.skillengine.effect.EffectType.SPELLATTACK);

		testDanuarReliquary(production);
		testInfinityShard(production, taunt, dispel, dmg);
		testIlluminaryObelisk(production);
		testSauroSupplyBase(production, taunt, dispel, dmg);
		testCrossAdapterAndRegression();

		System.out.println("OK: " + checks + " endgame encounter adapter checks (Danuar Reliquary, Infinity Shard, Illuminary Obelisk, Sauro Supply Base)");
	}

	private static void testDanuarReliquary(SkillData production) throws Exception {
		check(PlayerBotDanuarReliquary.isMap(301110000) && PlayerBotDanuarReliquary.isMap(301330000) && PlayerBotDanuarReliquary.isMap(301360000),
			"Danuar Reliquary recognizes normal, lucky and infernal maps");
		check(!PlayerBotDanuarReliquary.isMap(300800000) && !PlayerBotDanuarReliquary.isMap(110010000),
			"Danuar Reliquary rejects non-Reliquary maps");

		WorldMapInstance wmi = inst();
		for (int sceneryId : new int[] { 284385, 284386, 284387, 284528 }) {
			FakeNpc s = npc(sceneryId, sceneryId, 301110000, wmi, 256, 258, 242, 1000, "noaction");
			check(PlayerBotEncounters.scenery(s) && !PlayerBotEncounters.attackable(s),
				"Danuar scenery " + sceneryId + " is excluded from targeting");
		}

		// Clone discrimination (Normal + Infernal + visible Malevolence 21181 buff)
		FakeNpc real = npc(1, 284383, 301110000, wmi, 255, 293, 253, 50000, "modors_clone");
		FakeNpc fake = npc(2, 284384, 301110000, wmi, 257, 260, 249, 10000, "modors_clone");
		fake.effects.buffs.add(21181);
		FakeNpc realInf = npc(3, 855244, 301360000, wmi, 232, 263, 248, 50000, "modors_clone");
		FakeNpc fakeInf = npc(4, 855245, 301360000, wmi, 271, 230, 250, 10000, "modors_clone");
		fakeInf.effects.buffs.add(21181);
		FakeNpc buggedRealWithBuff = npc(5, 284383, 301110000, wmi, 240, 235, 251, 5000, "modors_clone");
		buggedRealWithBuff.effects.buffs.add(21181);

		check(PlayerBotDanuarReliquary.isRealClone(284383, false) && PlayerBotDanuarReliquary.isRealClone(855244, false),
			"Normal and Infernal real clone IDs match without Malevolence");
		check(PlayerBotDanuarReliquary.isFakeClone(284384, true) && PlayerBotDanuarReliquary.isFakeClone(855245, true)
			&& PlayerBotDanuarReliquary.isFakeClone(284383, true),
			"Fake clone IDs and Malevolence-buffed clones are classified fake");

		FakePlayer bot = player(301110000, wmi, 256, 258, 242, List.of(real, fake, buggedRealWithBuff));
		check(PlayerBotEncounters.target(bot, Role.MELEE, 0, List.of(fake, real, buggedRealWithBuff)) == real,
			"Normal Reliquary picks real clone over closer lower-HP fake clones");
		check(PlayerBotEncounters.target(bot, Role.MELEE, 2, List.of(fake, real)) == null,
			"Danuar Reliquary respects explicit human focus/mark");

		FakePlayer infBot = player(301360000, wmi, 256, 258, 242, List.of(realInf, fakeInf));
		check(PlayerBotEncounters.target(infBot, Role.RANGED, 0, List.of(fakeInf, realInf)) == realInf,
			"Infernal Reliquary picks real clone 855244 over fake 855245");

		// Elevated Modor platform vs floor adds
		FakeNpc enraged = npc(10, 231305, 301110000, wmi, 255, 293, 253.8f, 500000, "enraged_queen_modor");
		FakeNpc floorAdd = npc(11, 284659, 301110000, wmi, 256, 270, 241.55f, 30000, "aggressive");
		FakePlayer groundBot = player(301110000, wmi, 256, 258, 242, List.of(enraged, floorAdd));
		check(PlayerBotEncounters.target(groundBot, Role.MELEE, 0, List.of(enraged, floorAdd)) == floorAdd,
			"DPS kills floor add while Modor is perched on an upper platform");
		check(PlayerBotEncounters.target(groundBot, Role.TANK, 0, List.of(enraged, floorAdd)) == floorAdd,
			"Tank grabs floor add while Modor is perched on an upper platform");
		enraged.z = 241.79f;
		check(PlayerBotEncounters.target(groundBot, Role.TANK, 0, List.of(enraged, floorAdd)) == enraged,
			"Tank holds ground-phase Modor over adds");
		check(PlayerBotEncounters.target(groundBot, Role.RANGED, 0, List.of(enraged, floorAdd)) == floorAdd,
			"DPS clears ground-phase adds before Modor");

		// Mechanic enemy admission without pulling unengaged encounters
		check(!PlayerBotEncounters.mechanicEnemy(bot, real, List.of(bot)),
			"Unengaged Danuar clone is not pulled automatically");
		fake.aggro.hating.add(bot);
		check(PlayerBotEncounters.mechanicEnemy(bot, real, List.of(bot)),
			"Real clone enters combat list once any clone hates the party");

		// Production emitter checks: vengeful_orb (21178, 20m) & malicious_ice_storm (21180, 9m)
		var prevSkillData = DataManager.SKILL_DATA;
		try {
			DataManager.SKILL_DATA = production;
			FakeNpc orb = npc(20, 284387, 301110000, wmi, 256, 259, 242.7f, 1000, "vengeful_orb");
			FakeNpc storm = npc(21, 284528, 301110000, wmi, 260, 260, 241.8f, 1000, "malicious_ice_storm");
			FakeNpc watcher = npc(22, 231305, 301110000, wmi, 256, 259, 242.7f, 1000, "enraged_queen_modor");
			watcher.known.npcs = List.of(orb, storm);
			var hazards = PlayerBotHazards.visible(watcher);
			check(hazards.stream().anyMatch(a -> a.radius() == 20 && a.altitude() == 30),
				"Vengeful Orb 21178 (20m radius) is detected immediately before cast starts");
			check(hazards.stream().anyMatch(a -> a.radius() == 9 && a.altitude() == 30),
				"Malicious Ice Storm 21180 (9m radius) is detected immediately before cast starts");
		} finally {
			DataManager.SKILL_DATA = prevSkillData;
		}
	}

	private static void testInfinityShard(SkillData production, SkillTemplate taunt, SkillTemplate dispel, SkillTemplate dmg) throws Exception {
		WorldMapInstance wmi = inst();
		check(PlayerBotEncounters.cancelsDisallowedCast(300800000), "Infinity Shard cancels newly shielded mid-cast spells");
		check(PlayerBotEncounters.scenery(npc(1, 231104, 300800000, wmi, 128, 138, 113, 1, "no_dmg_no_action")),
			"Ide Pool 231104 is scenery");
		check(PlayerBotEncounters.scenery(npc(2, 730741, 300800000, wmi, 129, 138, 112, 1, "general")),
			"Center barrier 730741 is scenery");

		FakeNpc hyperion = npc(10, 231073, 300800000, wmi, 128.8f, 138.1f, 113.8f, 1000000, "hyperion");
		FakeNpc gen1 = npc(11, 231074, 300800000, wmi, 106.5f, 139.8f, 112.1f, 100, "onedmg_passive");
		FakeNpc gen2 = npc(12, 231078, 300800000, wmi, 127.4f, 163.1f, 129.2f, 100, "onedmg_passive");
		FakeNpc guard1 = npc(13, 231083, 300800000, wmi, 108.6f, 145.4f, 114.0f, 50000, "aggressive");
		FakeNpc resA = npc(14, 231092, 300800000, wmi, 108.5f, 139.0f, 132.6f, 30000, "ide_resonator");
		FakeNpc resB = npc(15, 231093, 300800000, wmi, 126.5f, 154.5f, 131.5f, 30000, "ide_resonator");
		FakeNpc resShielded = npc(16, 231094, 300800000, wmi, 146.7f, 139.1f, 132.7f, 30000, "ide_resonator");
		FakeNpc medic = npc(17, 231098, 300800000, wmi, 112, 122, 123, 20000, "aggressive");
		FakeNpc combatAdd = npc(18, 231096, 300800000, wmi, 112, 123, 123, 20000, "aggressive");
		FakeNpc tyrhund = npc(19, 231103, 300800000, wmi, 128, 136, 114, 20000, "aggressive");
		FakeNpc turret = npc(20, 231102, 300800000, wmi, 107, 142, 127, 20000, "aggressive");

		hyperion.effects.buffs.add(21254);
		gen2.effects.buffs.add(21371);
		resShielded.effects.buffs.add(21371);

		FakePlayer bot = player(300800000, wmi, 120, 140, 114, List.of(hyperion, gen1, gen2, guard1, resA, resB, resShielded, medic, combatAdd, tyrhund, turret));
		check(!PlayerBotEncounters.allowsAttack(bot, hyperion) && !PlayerBotEncounters.allowsAttack(bot, gen2)
			&& !PlayerBotEncounters.allowsAttack(bot, resShielded),
			"Shielded Hyperion (21254), generator (21371) and resonator (21371) reject attacks");
		check(PlayerBotEncounters.allowsAttack(bot, gen1) && PlayerBotEncounters.allowsAttack(bot, resA),
			"Unshielded generator and resonator accept attacks");
		check(PlayerBotEncounters.allowsSkill(bot, hyperion, taunt, 0)
			&& !PlayerBotEncounters.allowsSkill(bot, hyperion, dmg, 0)
			&& !PlayerBotEncounters.allowsSkill(bot, hyperion, dispel, 0),
			"Shielded Hyperion allows pure taunt only, blocking damage and wasted dispels");
		check(!PlayerBotEncounters.allowsSkill(bot, gen2, taunt, 0)
			&& !PlayerBotEncounters.allowsSkill(bot, gen2, dmg, 0),
			"Shielded generator blocks both damage and taunt");

		// Opening generator phase
		check(PlayerBotEncounters.target(bot, Role.MELEE, 0, List.of(hyperion, gen2, guard1, gen1)) == gen1,
			"Unshielded Ide Forcefield Generator takes priority over guard and shielded actors");
		check(PlayerBotEncounters.target(bot, Role.MELEE, 0, List.of(hyperion, gen2, guard1)) == guard1,
			"Generator guard is targeted to strip 21371 from its paired generator");

		// Hyperion phase: unshielded resonator casting permanent charge wins
		hyperion.effects.buffs.clear();
		resA.casting = castingSkill(production.getSkillTemplate(21257));
		resB.casting = castingSkill(production.getSkillTemplate(21382));
		check(PlayerBotEncounters.target(bot, Role.RANGED, 0, List.of(hyperion, turret, tyrhund, combatAdd, medic, resShielded, resA, resB)) == resB,
			"DPS targets unshielded resonator casting permanent wipe-charge 21382 first");
		check(PlayerBotEncounters.target(bot, Role.RANGED, 0, List.of(hyperion, turret, tyrhund, combatAdd, medic, resShielded)) == medic,
			"After resonators, DPS kills Hyperion Defense Medic before other adds");
		check(PlayerBotEncounters.target(bot, Role.RANGED, 0, List.of(hyperion, turret, tyrhund, combatAdd)) == combatAdd,
			"Combat adds precede Tyrhund, turret and Hyperion");
		check(PlayerBotEncounters.target(bot, Role.RANGED, 0, List.of(hyperion, turret, tyrhund)) == tyrhund,
			"Tyrhund precedes turret and Hyperion");
		check(PlayerBotEncounters.target(bot, Role.RANGED, 0, List.of(hyperion, turret)) == turret,
			"Turret precedes Hyperion");
		check(PlayerBotEncounters.target(bot, Role.TANK, 0, List.of(hyperion, resA, medic, tyrhund)) == hyperion,
			"Tank keeps unshielded Hyperion while DPS handles resonators and adds");
		check(PlayerBotEncounters.target(bot, Role.RANGED, 99, List.of(hyperion, resB)) == null,
			"Infinity Shard respects explicit human focus/mark");

		// mechanicEnemy gating
		check(!PlayerBotEncounters.mechanicEnemy(bot, resA, List.of(bot)), "Unengaged Infinity Shard does not auto-pull");
		hyperion.aggro.hating.add(bot);
		check(PlayerBotEncounters.mechanicEnemy(bot, resA, List.of(bot)) && !PlayerBotEncounters.mechanicEnemy(bot, resShielded, List.of(bot)),
			"Engaged Hyperion admits unshielded resonator only");

		// Production Hyperion hazard shapes
		var blast = PlayerBotHazards.from(production.getSkillTemplate(21241).getProperties(), 128, 138, 114, 0, 0);
		var sweep = PlayerBotHazards.from(production.getSkillTemplate(21244).getProperties(), 128, 138, 114, 0, 0);
		var howl = PlayerBotHazards.from(production.getSkillTemplate(21246).getProperties(), 128, 138, 114, 0, 0);
		check(blast != null && blast.radius() == 7 && sweep != null && sweep.shape() == Shape.CONE && sweep.angle() == 240
			&& howl != null && howl.radius() == 20,
			"Hyperion 21241 (7m), 21244 (240deg cone) and 21246 (20m) parse cleanly");
	}

	private static void testIlluminaryObelisk(SkillData production) throws Exception {
		check(PlayerBotIlluminaryObelisk.isMap(301230000) && PlayerBotIlluminaryObelisk.isMap(301370000),
			"Illuminary Obelisk recognizes normal and infernal maps");
		check(PlayerBotIlluminaryObelisk.finalChargeNpcId(702010) == 702220
			&& PlayerBotIlluminaryObelisk.finalChargeNpcId(702011) == 702223
			&& PlayerBotIlluminaryObelisk.finalChargeNpcId(702012) == 702226
			&& PlayerBotIlluminaryObelisk.finalChargeNpcId(702013) == 702229,
			"All 4 Shield Generators map to their exact final charge pillars");

		WorldMapInstance wmi = inst();
		for (int id : new int[] { 702010, 702011, 702012, 702013, 702014, 702017, 702218, 702229, 702216, 730886, 702009, 730905, 284859, 284860 }) {
			FakeNpc s = npc(id, id, 301230000, wmi, 255, 293, 321, 1, "noaction");
			check(PlayerBotEncounters.scenery(s) && !PlayerBotEncounters.attackable(s),
				"Illuminary non-target/mine " + id + " is excluded from targeting");
		}

		FakeNpc eastGen = npc(1, 702010, 301230000, wmi, 255, 293, 321, 10000, "eastern_generator");
		FakeNpc dynatoum = npc(2, 233740, 301230000, wmi, 255, 255, 455, 800000, "dynatoum");
		FakeNpc repair = npc(3, 284861, 301230000, wmi, 261, 261, 455, 15000, "dynatoum_maintenance_device");
		FakeNpc waveHealer = npc(4, 233732, 301230000, wmi, 255, 300, 321, 20000, "aggressive_no_loot");
		FakeNpc genAttacker = npc(5, 233720, 301230000, wmi, 255, 295, 321, 20000, "aggressive_no_loot");
		setField(VisibleObject.class, genAttacker, "target", eastGen);
		FakeNpc special = npc(6, 233880, 301230000, wmi, 255, 315, 321, 20000, "aggressive_no_loot");
		FakeNpc normalWave = npc(7, 233720, 301230000, wmi, 255, 318, 321, 20000, "aggressive_no_loot");

		FakePlayer bot = player(301230000, wmi, 255, 296, 321, List.of(eastGen, dynatoum, repair, waveHealer, genAttacker, special, normalWave));
		check(PlayerBotEncounters.target(bot, Role.MELEE, 0, List.of(dynatoum, normalWave, special, genAttacker, waveHealer, repair)) == repair,
			"Maintenance Device 284861 beats all other targets");
		check(PlayerBotEncounters.target(bot, Role.MELEE, 0, List.of(dynatoum, normalWave, special, genAttacker, waveHealer)) == waveHealer,
			"Wave healer beats generator attacker and specials");
		check(PlayerBotEncounters.target(bot, Role.MELEE, 0, List.of(dynatoum, normalWave, special, genAttacker)) == genAttacker,
			"Enemy actively attacking Shield Generator beats idle special");
		check(PlayerBotEncounters.target(bot, Role.MELEE, 0, List.of(dynatoum, normalWave, special)) == special,
			"Wave bomber/special beats normal wave unit");
		check(PlayerBotEncounters.target(bot, Role.TANK, 0, List.of(dynatoum, repair, genAttacker)) == dynatoum,
			"Tank holds Dynatoum while DPS destroys Maintenance Device");
		check(PlayerBotEncounters.target(bot, Role.MELEE, 77, List.of(dynatoum, repair)) == null,
			"Illuminary Obelisk respects explicit human focus/mark");

		check(PlayerBotEncounters.mechanicEnemy(bot, genAttacker, List.of(bot)) && !PlayerBotEncounters.mechanicEnemy(bot, normalWave, List.of(bot)),
			"Wave unit targeting Shield Generator within 40m is admitted; idle unit is not");
		check(!PlayerBotEncounters.mechanicEnemy(bot, repair, List.of(bot)), "Maintenance Device not pulled while Dynatoum is idle");
		dynatoum.aggro.hating.add(bot);
		check(PlayerBotEncounters.mechanicEnemy(bot, repair, List.of(bot)), "Maintenance Device admitted once Dynatoum is engaged");

		// Production Dynatoum hazard shapes
		var pepper = PlayerBotHazards.from(production.getSkillTemplate(21531).getProperties(), 0, 0, 0, 0, 0);
		var layWaste = PlayerBotHazards.from(production.getSkillTemplate(21532).getProperties(), 0, 0, 0, 0, 0);
		var gas = PlayerBotHazards.from(production.getSkillTemplate(21533).getProperties(), 0, 0, 0, 0, 0);
		var directStrike = PlayerBotHazards.from(production.getSkillTemplate(21527).getProperties(), 0, 0, 0, 0, 0);
		var mine = PlayerBotHazards.from(production.getSkillTemplate(21534).getProperties(), 0, 0, 0, 0, 0);
		check(pepper != null && pepper.radius() == 9 && gas != null && gas.radius() == 10 && mine != null && mine.radius() == 3,
			"Dynatoum 21531 (9m), 21533 (10m) and mine 21534 (3m) parse cleanly");
		check(layWaste != null && layWaste.shape() == Shape.DONUT && layWaste.risk(new Point(0, 0, 0)) == 0 && layWaste.risk(new Point(6, 0, 0)) > 0,
			"Dynatoum 21532 Lay Waste donut preserves its 4m safe inner pocket");
		var escape = PlayerBotHazards.escape(new Point(6, 0, 0), List.of(layWaste), (byte) 0);
		check(escape != null && layWaste.risk(escape) == 0, "Escape steps into Dynatoum 21532 safe inner pocket");
		check(directStrike != null && directStrike.shape() == Shape.LINE && directStrike.valid()
			&& directStrike.risk(new Point(38, 0, 0)) > 0 && directStrike.risk(new Point(38, 10, 0)) == 0 && directStrike.risk(new Point(-5, 0, 0)) == 0,
			"Dynatoum 21527 Direct Strike 40m line passes LINE valid() cap and matches geometry");
		check(!new Area(0, 0, 0, 36, 0, 0, 0, 0, 1, Shape.CIRCLE).valid(),
			"Non-LINE hazards retain the strict 35m max radius cap");
	}

	private static void testSauroSupplyBase(SkillData production, SkillTemplate taunt, SkillTemplate dispel, SkillTemplate dmg) throws Exception {
		WorldMapInstance wmi = inst();
		check(PlayerBotEncounters.cancelsDisallowedCast(301130000), "Sauro Supply Base cancels newly shielded mid-cast spells");
		check(PlayerBotEncounters.scenery(npc(1, 284436, 301130000, wmi, 900, 890, 411, 1, "useSkillAndDie"))
			&& PlayerBotEncounters.scenery(npc(2, 230847, 301130000, wmi, 254, 364, 160, 1, "noaction")),
			"Sheba channeler 284436 and key chest 230847 are scenery");
		check(PlayerBotEncounters.attackable(npc(3, 230848, 301130000, wmi, 254, 364, 160, 10000, "aggressive")),
			"Ambush chest 230848 stays attackable when pulled");

		FakeNpc drone = npc(10, 230843, 301130000, wmi, 497, 488, 182, 10000, "sauro_drone");
		FakeNpc rohuka = npc(11, 230849, 301130000, wmi, 600, 354, 203, 200000, "aggressive");
		FakeNpc ahuradim = npc(12, 230857, 301130000, wmi, 704, 890, 411, 400000, "guard_captain_ahuradim");
		FakeNpc gen1 = npc(13, 284437, 301130000, wmi, 689, 890, 411, 50000, "guard_captain_ahuradim_generator");
		FakeNpc gen2 = npc(14, 284445, 301130000, wmi, 710, 875, 411, 50000, "guard_captain_ahuradim_generator");
		FakeNpc sheba = npc(15, 230858, 301130000, wmi, 900, 890, 411, 400000, "brigade_general_sheba");
		FakeNpc shebaAdd = npc(16, 284435, 301130000, wmi, 891, 881, 411, 30000, "aggressive");

		FakePlayer bot = player(301130000, wmi, 700, 890, 411, List.of(ahuradim, gen1, gen2, sheba, shebaAdd));
		check(!PlayerBotSauroSupplyBase.generatorActive(false, 0, false), "Inactive Ahuradim generator stays ignored");
		check(PlayerBotSauroSupplyBase.generatorActive(true, 0, false)
			&& PlayerBotSauroSupplyBase.generatorActive(false, 21200, false)
			&& PlayerBotSauroSupplyBase.generatorActive(false, 0, true),
			"Ahuradim generator activates on shield 21191, cast 21200 or targeting Ahuradim");
		check(PlayerBotEncounters.target(bot, Role.RANGED, 0, List.of(ahuradim, gen1, gen2)) == ahuradim,
			"Unshielded Ahuradim with idle generators is focused directly");

		setField(VisibleObject.class, gen1, "target", ahuradim);
		check(PlayerBotEncounters.target(bot, Role.RANGED, 0, List.of(ahuradim, gen1, gen2)) == gen1,
			"DPS interrupts generator targeting Ahuradim before 21191 completes");
		setField(VisibleObject.class, gen1, "target", null);
		ahuradim.effects.buffs.add(21191);
		check(!PlayerBotEncounters.allowsAttack(bot, ahuradim)
			&& PlayerBotEncounters.allowsSkill(bot, ahuradim, taunt, 0)
			&& !PlayerBotEncounters.allowsSkill(bot, ahuradim, dmg, 0)
			&& !PlayerBotEncounters.allowsSkill(bot, ahuradim, dispel, 0),
			"Shielded Ahuradim (21191) accepts pure taunt only");
		check(PlayerBotEncounters.target(bot, Role.RANGED, 0, List.of(ahuradim, gen1, gen2)) == gen1,
			"DPS switches immediately to generator while Ahuradim holds 21191");
		ahuradim.aggro.hating.add(bot);
		check(PlayerBotEncounters.mechanicEnemy(bot, gen1, List.of(bot)),
			"Active generator admitted while Ahuradim is engaged");

		check(PlayerBotEncounters.target(bot, Role.MELEE, 0, List.of(rohuka, drone)) == drone,
			"Sauro drone 230843 beats key-room boss to stop Red Alert");
		check(PlayerBotEncounters.target(bot, Role.RANGED, 0, List.of(sheba, shebaAdd)) == shebaAdd,
			"DPS clears Sheba's Corrupted Danuar adds before Sheba");
		check(PlayerBotEncounters.target(bot, Role.TANK, 0, List.of(sheba, shebaAdd)) == sheba,
			"Tank holds Sheba while DPS kills adds");
		check(PlayerBotEncounters.target(bot, Role.MELEE, 55, List.of(sheba, shebaAdd)) == null,
			"Sauro Supply Base respects explicit human focus/mark");

		// Production Sheba/Ahuradim AoE templates
		var outOfBody = PlayerBotHazards.from(production.getSkillTemplate(21183).getProperties(), 0, 0, 0, 0, 0);
		var wailing = PlayerBotHazards.from(production.getSkillTemplate(21186).getProperties(), 0, 0, 0, 0, 0);
		var doom = PlayerBotHazards.from(production.getSkillTemplate(21188).getProperties(), 0, 0, 0, 0, 0);
		var ignition = PlayerBotHazards.from(production.getSkillTemplate(21425).getProperties(), 0, 0, 0, 0, 0);
		var explosion = PlayerBotHazards.from(production.getSkillTemplate(21190).getProperties(), 0, 0, 0, 0, 0);
		check(outOfBody != null && outOfBody.shape() == Shape.LINE && outOfBody.radius() == 30
			&& wailing != null && wailing.shape() == Shape.CONE && wailing.angle() == 180
			&& doom != null && doom.radius() == 10 && ignition != null && ignition.angle() == 150
			&& explosion != null && explosion.radius() == 10,
			"Sheba and Ahuradim AoE skill templates parse cleanly");
	}

	private static void testCrossAdapterAndRegression() throws Exception {
		check(PlayerBotEncounters.cancelsDisallowedCast(310110000) && PlayerBotEncounters.cancelsDisallowedCast(300040000)
			&& !PlayerBotEncounters.cancelsDisallowedCast(110010000),
			"Existing Theobomos/Dark Poeta cast cancellation preserved; Sanctum excluded");
		check(PlayerBotEncounters.requiredProtection(true, false) == 20535
			&& PlayerBotEncounters.requiredProtection(false, true) == 20536
			&& PlayerBotEncounters.requiredProtection(true, true) == -1
			&& PlayerBotEncounters.matchingFlame(282997, 20535),
			"Vasharti shield/flame protection contract preserved");
		WorldMapInstance wmi = inst();
		FakeNpc foreignBoss = npc(1, 231073, 300040000, wmi, 0, 0, 0, 10000, "hyperion");
		FakePlayer darkPoetaBot = player(300040000, wmi, 0, 0, 0, List.of(foreignBoss));
		check(PlayerBotEncounters.target(darkPoetaBot, Role.RANGED, 0, List.of(foreignBoss)) == null
			&& !PlayerBotEncounters.scenery(foreignBoss)
			&& PlayerBotEncounters.attackable(foreignBoss),
			"Endgame adapters stay completely inert on non-endgame maps");
	}
}
