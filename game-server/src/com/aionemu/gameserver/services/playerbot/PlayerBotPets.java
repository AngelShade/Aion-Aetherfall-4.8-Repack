package com.aionemu.gameserver.services.playerbot;

import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.EmotionType;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Summon;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.gameobjects.state.CreatureState;
import com.aionemu.gameserver.model.summons.SummonMode;
import com.aionemu.gameserver.model.summons.UnsummonType;
import com.aionemu.gameserver.network.aion.serverpackets.SM_EMOTION;
import com.aionemu.gameserver.services.summons.SummonsService;
import com.aionemu.gameserver.skillengine.properties.FirstTargetAttribute;
import com.aionemu.gameserver.skillengine.properties.TargetRelationAttribute;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.world.geo.GeoService;

/** Drives an owned spirit through normal summon modes, learned orders and attack timing. */
final class PlayerBotPets {
	private static final long STUCK_RELEASE_MS = 12_000L;
	private static final double STUCK_RELEASE_DISTANCE = 25.0;
	private Summon current;
	private volatile PlayerBotNavigation navigation;
	private long nextAttack;
	private boolean returning;
	// Stuck watchdog: physical progress anchor so a spirit actively chasing a running master is not dismissed.
	private double bestDistance=Double.POSITIVE_INFINITY;
	private PlayerBotNavigation.Point progressAnchor;
	private long progressAt;
	static boolean stuckExpired(double distance, boolean guardMode, boolean movingPhysically, boolean planning, boolean masterCasting, long stalledMs) {
		return guardMode && !movingPhysically && !planning && !masterCasting && distance > STUCK_RELEASE_DISTANCE && stalledMs >= STUCK_RELEASE_MS;
	}
	boolean waitingForSearchTurn() { var currentNavigation=navigation;return currentNavigation!=null && currentNavigation.waitingForSearchTurn(); }
	boolean needsFollow(Player master) {
		Summon pet=master.getSummon();
		return !master.isDead() && pet!=null && pet.isSpawned() && !pet.isDead() && !pet.isBeingReleased()
			&& pet.canPerformMove() && !pet.isCasting() && pet.getWorldId()==master.getWorldId() && pet.getInstanceId()==master.getInstanceId()
			&& (returning || PositionUtil.getDistance(pet,master)>35
				|| pet.getMode()==SummonMode.ATTACK && pet.getTarget() instanceof Creature target && !target.isDead() && target.isSpawned()
				|| pet.getMode()==SummonMode.GUARD && pet.getNextSkillOrder()==null && PositionUtil.getDistance(pet,master)>3.5);
	}
	private Summon prepare(Player master) {
		Summon pet = master.getSummon();
		if (pet == null || pet.isDead() || !pet.isSpawned() || pet.isBeingReleased()) return null;
		if (current != pet) {
			if(navigation!=null)navigation.stop();
			current = pet; pet.enablePlayerBotMovement(); navigation = new PlayerBotNavigation(pet); nextAttack = 0; returning=false;
			bestDistance=Double.POSITIVE_INFINITY; progressAnchor=new PlayerBotNavigation.Point(pet.getX(),pet.getY(),pet.getZ()); progressAt=System.currentTimeMillis();
		}
		if (pet.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotSummonMoveController move && move.hasFailed()) {
			release(master); return null;
		}
		if (!pet.getController().checkMasterRange()) { if(navigation!=null)navigation.stop(); return null; }
		if (pet.getWorldId() != master.getWorldId() || pet.getInstanceId() != master.getInstanceId()) { release(master); return null; }
		syncFlight(master, pet);
		return pet;
	}
	private static void syncFlight(Player master, Summon pet) {
		if (!pet.isPet() || !master.isPlayerBot()) return;
		if (master.isFlying()) {
			if (!pet.isInState(CreatureState.FLYING)) {
				pet.setState(CreatureState.FLYING);
				PacketSendUtility.broadcastToSightedPlayers(pet, new SM_EMOTION(pet, EmotionType.FLY), true);
			}
		} else if (pet.isInState(CreatureState.FLYING)) {
			float ground = GeoService.getInstance().getZ(pet.getWorldId(), pet.getX(), pet.getY(), pet.getZ(), pet.getInstanceId());
			if (!Float.isFinite(ground) || Math.abs(pet.getZ() - ground) <= 1.5f
				|| Math.abs(pet.getZ() - master.getZ()) <= 2.0f && PositionUtil.isInRange(pet, master, 5f)) {
				pet.unsetState(CreatureState.FLYING);
				PacketSendUtility.broadcastToSightedPlayers(pet, new SM_EMOTION(pet, EmotionType.LAND), true);
			}
		}
	}
	/** Guard following stays alive even while the master's combat/activity loop returns early. */
	boolean follow(Player master,boolean mayMove) {
		Summon pet=master.getSummon();
		if(pet!=null && pet.getController() instanceof com.aionemu.gameserver.controllers.SiegeWeaponController)return false;
		pet=prepare(master);if(pet==null)return false;
		if(master.isDead() || master.isUsingFlightTransporterOrWindstream())return false;
		navigation.record(master);
		double distance=PositionUtil.getDistance(pet,master);
		long now=System.currentTimeMillis();
		// An attack-mode spirit whose target is gone (dead, despawned or far from the
		// master) kept ATTACK mode and never followed: only GUARD mode walks after the master.
		if(pet.getMode()!=SummonMode.GUARD && pet.getNextSkillOrder()==null && !pet.isCasting()
			&& (!(pet.getTarget() instanceof com.aionemu.gameserver.model.gameobjects.Creature target) || target.isDead() || !target.isSpawned()
				|| PositionUtil.getDistance(target,master)>35)) {
			SummonsService.guardMode(pet);pet.setTarget(null);
		}
		if(distance>35)returning=true;
		else if(distance<=5)returning=false;
		boolean movedPhysically = progressAnchor == null
			|| PositionUtil.getDistance(pet, progressAnchor.x(), progressAnchor.y(), progressAnchor.z()) >= 0.75;
		if(distance<=8 || distance<bestDistance-1 || movedPhysically || pet.getMode()!=SummonMode.GUARD){
			bestDistance=distance;
			progressAnchor=new PlayerBotNavigation.Point(pet.getX(),pet.getY(),pet.getZ());
			progressAt=now;
		} else if(stuckExpired(distance, pet.getMode()==SummonMode.GUARD, false, navigation.planningRoute(), master.isCasting(), now-progressAt)){
			navigation.stop();PlayerBotFollowSpeed.close(pet);SummonsService.release(pet,UnsummonType.DISTANCE);current=null;navigation=null;returning=false;progressAnchor=null;return true;
		}
		if(returning) {
			pet.clearSkillOrders();
			if(pet.isCasting())pet.getController().cancelCurrentSkill(null);
			if(pet.getMode()!=SummonMode.GUARD)SummonsService.guardMode(pet);
			if(pet.getTarget()!=null)pet.setTarget(null);
		}
		if(mayMove && pet.canPerformMove() && !pet.isCasting() && pet.getMode()==SummonMode.GUARD && pet.getNextSkillOrder()==null) {
			var hazards=PlayerBotHazards.visible(pet);navigation.hazards(hazards);
			if(PlayerBotHazards.risk(new PlayerBotNavigation.Point(pet.getX(),pet.getY(),pet.getZ()),hazards)>0)navigation.escapeHazards();
			else if(distance>3.5)navigation.followMaster(master,3);
			else navigation.stop();
		}
		return returning;
	}
	private static void engage(Summon pet, Creature enemy) {
		if (pet.getTarget() != enemy) pet.setTarget(enemy);
		if (pet.getMode() != SummonMode.ATTACK) {
			if (pet.getKnownList().getObject(enemy.getObjectId()) == null) pet.getKnownList().update();
			pet.getController().attackMode(enemy.getObjectId());
		}
	}
	void tick(Player master, Creature enemy, boolean mayMove, boolean active, boolean withholdDamage) {
		Summon summoned=master.getSummon();
		if(summoned!=null && summoned.getController() instanceof com.aionemu.gameserver.controllers.SiegeWeaponController)return;
		var cast=summoned==null ? null : summoned.getCastingSkill();
		if(cast!=null && cast.getFirstTarget() instanceof Npc held && PlayerBotMarks.nativeCcMarked(master,held)) {
			summoned.clearSkillOrders(); summoned.getController().cancelCurrentSkill(null);
		}
		if(enemy instanceof Npc held && PlayerBotMarks.nativeCcMarked(master,held))enemy=null;
		boolean hasEnemy = active && enemy != null && PlayerBotService.allowsTarget(master, enemy)
			&& (!(enemy instanceof Npc npc) || PlayerBotEncounters.allowsAttack(summoned != null ? summoned : master, npc));
		// When actively engaging an enemy, run leash/trail housekeeping without walking back to master first.
		if(follow(master, mayMove && (!hasEnemy || returning)))return;
		Summon pet=master.getSummon();
		if(pet==null || pet.isDead() || !pet.isSpawned() || pet.isBeingReleased())return;
		if (!active) {
			pet.clearSkillOrders();
			if (pet.isCasting()) pet.getController().cancelCurrentSkill(null);
			enemy = null;
		}
		var hazards = PlayerBotHazards.visible(pet);
		navigation.hazards(hazards);
		if (mayMove && pet.canPerformMove() && PlayerBotHazards.risk(new PlayerBotNavigation.Point(pet.getX(), pet.getY(), pet.getZ()), hazards) > 0) {
			pet.clearSkillOrders(); pet.getController().cancelCurrentSkill(null);
			if (!navigation.escapeHazards()) navigation.stop();
			return;
		}
		if (pet.isCasting()) return;
		var order = pet.getNextSkillOrder();
		if (order != null) {
			var template = DataManager.SKILL_DATA.getSkillTemplate(order.getSkillId());
			boolean defensiveOrder = template != null
				&& template.getProperties() != null
				&& template.getProperties().getTargetRelation() != TargetRelationAttribute.ENEMY
				&& template.hasAnyEffect(
					com.aionemu.gameserver.skillengine.effect.EffectType.HEAL,
					com.aionemu.gameserver.skillengine.effect.EffectType.HEALINSTANT,
					com.aionemu.gameserver.skillengine.effect.EffectType.CASEHEAL,
					com.aionemu.gameserver.skillengine.effect.EffectType.DISPELDEBUFF,
					com.aionemu.gameserver.skillengine.effect.EffectType.DISPELDEBUFFMENTAL,
					com.aionemu.gameserver.skillengine.effect.EffectType.DISPELDEBUFFPHYSICAL,
					com.aionemu.gameserver.skillengine.effect.EffectType.SHIELD);
			if (template == null || !order.getTarget().isSpawned() || order.getTarget().isDead()
				|| order.getTarget() instanceof Npc held && PlayerBotMarks.nativeCcMarked(master,held)
				|| !defensiveOrder && withholdDamage && pet.isEnemy(order.getTarget()) && !(order.getTarget().isCasting() && PlayerBotSkills.canInterrupt(template))
				|| !PlayerBotService.allowsTarget(master, order.getTarget())
				|| order.getTarget() instanceof Npc npc && !PlayerBotEncounters.allowsAttack(pet, npc)) { pet.retrieveNextSkillOrder(); return; }
			var props = template.getProperties();
			boolean selfCenteredEnemyArea = props != null && props.getFirstTarget() == FirstTargetAttribute.ME
				&& props.getTargetRelation() == TargetRelationAttribute.ENEMY;
			if (!defensiveOrder && selfCenteredEnemyArea && withholdDamage && (enemy == null || !(enemy.isCasting() && PlayerBotSkills.canInterrupt(template)))) {
				pet.retrieveNextSkillOrder(); return;
			}
			Creature approachTarget = selfCenteredEnemyArea && enemy != null ? enemy : order.getTarget();
			float range = selfCenteredEnemyArea
				? Math.max(1.5f, Math.max(props.getEffectiveRange(), props.getEffectiveDist()) - 2f)
				: Math.max(1f, props == null ? 1f : props.getFirstTargetRange());
			if (approachTarget != pet && (!PositionUtil.isInRange(pet, approachTarget, range, false) || !GeoService.getInstance().canSee(pet, approachTarget))) {
				if (mayMove) navigation.approach(approachTarget, Math.max(1f, range - 0.3f)); else navigation.stop();
				return;
			}
			navigation.stop();
			pet.getController().useSkill(pet.retrieveNextSkillOrder());
			nextAttack = Math.max(nextAttack, System.currentTimeMillis() + Math.max(400, template.getDuration()));
			if (enemy != null && !withholdDamage && PlayerBotService.allowsTarget(master, enemy)
				&& (!(enemy instanceof Npc npc) || PlayerBotEncounters.allowsAttack(pet, npc))) {
				engage(pet, enemy);
			}
			return;
		}
		if (enemy == null || !PlayerBotService.allowsTarget(master, enemy) || enemy instanceof Npc npc && !PlayerBotEncounters.allowsAttack(pet, npc)) {
			if (pet.getMode() != SummonMode.GUARD) SummonsService.guardMode(pet);
			if (pet.getTarget() != null) pet.setTarget(null);
			if (mayMove && PositionUtil.getDistance(pet, master) > 3.5) navigation.followMaster(master, 3);
			else navigation.stop();
			return;
		}
		// During a brief threat hold or sleep pause on a live enemy, pause attacks in place
		// instead of resetting to GUARD and dragging the spirit all the way back to the ranged master.
		if (withholdDamage) {
			navigation.stop();
			return;
		}
		engage(pet, enemy);
		float range = Math.max(1.5f, pet.getGameStats().getAttackRange().getCurrent() / 1000f);
		boolean visible = GeoService.getInstance().canSee(pet, enemy);
		boolean inStaticRange = PositionUtil.isInRange(pet, enemy, range, false);
		if (!inStaticRange || !visible) {
			if (mayMove) navigation.approach(enemy, Math.max(1f, range - 0.3f)); else navigation.stop();
		} else {
			navigation.stop();
		}
		if (visible && (inStaticRange || PositionUtil.isInAttackRange(pet, enemy, range))
			&& System.currentTimeMillis() >= Math.max(nextAttack, pet.getController().getNextAttackMillis()) && pet.canAttack()) {
			int speed = Math.max(300, pet.getGameStats().getAttackSpeed().getCurrent());
			pet.getController().attackTarget(enemy, Math.min(500, speed / 3), false);
			nextAttack = System.currentTimeMillis() + speed;
		}
	}
	void stop(Player master) {
		if (navigation != null) navigation.stop();
		Summon pet = master.getSummon();
		if (pet != null && !pet.isBeingReleased()) {
			PlayerBotFollowSpeed.close(pet);
			pet.clearSkillOrders();
			pet.getController().cancelCurrentSkill(null);
			SummonsService.guardMode(pet); pet.setTarget(null);
			if (pet.isPet() && master.isPlayerBot() && pet.isInState(CreatureState.FLYING) && !master.isFlying()) {
				pet.unsetState(CreatureState.FLYING);
				PacketSendUtility.broadcastToSightedPlayers(pet, new SM_EMOTION(pet, EmotionType.LAND), true);
			}
		}
	}
	void release(Player master) {
		stop(master);
		Summon pet = master.getSummon();
		if (pet != null) {
			if (pet.isPet() && master.isPlayerBot() && pet.isInState(CreatureState.FLYING))
				pet.unsetState(CreatureState.FLYING);
			SummonsService.release(pet, UnsummonType.LOGOUT);
		}
		current = null; navigation = null; returning=false; progressAnchor=null;
	}
}
