package com.aionemu.gameserver.services.dynamicevents;

import java.util.ArrayList;
import java.util.List;

import com.aionemu.gameserver.configs.main.DynamicEventConfig;
import com.aionemu.gameserver.model.Race;

/** Zone meta event and fixed-landmark World Boss definition loaded from config/dynamic-events/metas.json. */
public final class EventMeta {

	public String id = "", race = "", title = "", landmark = "";
	public int map, bossNpcId, bossLevel, preEventCount = 1, namedDrop;
	public float x, y, z;
	public List<String> preEventChains = new ArrayList<>();
	public EventChain.Schedule schedule;
	public List<Integer> phases = new ArrayList<>();
	public String announcePre = "", announceBoss = "", announceWin = "", announceFail = "";

	public Race faction() {
		return Race.valueOf(race);
	}

	public DynamicEvent.Spot spot() {
		return new DynamicEvent.Spot(x, y, z);
	}

	/** Synthetic single-stage [Group Event] BOSS chain backing this zone meta's World Boss fight. */
	public EventChain bossChain() {
		var chain = new EventChain();
		chain.id = "meta-" + id;
		chain.title = title;
		chain.minLevel = 1;
		chain.maxLevel = 65;
		chain.weight = 1;
		chain.trigger = EventChain.WARDEN;
		chain.occupyOnFailure = false;
		chain.namedDrop = namedDrop;
		chain.first = "world-boss";

		var stage = new EventChain.Stage();
		stage.id = "world-boss";
		stage.type = "BOSS";
		stage.rating = "BOSS";
		stage.title = landmark;
		stage.objective = "Defeat " + title;
		stage.count = 3;
		stage.wave = 4;
		stage.perParticipant = 25;
		stage.seconds = Math.clamp(DynamicEventConfig.META_BOSS_TIME_SECONDS, 30, 1800);
		stage.group = true;
		stage.phases = new ArrayList<>(phases);
		stage.say.start.add("boss|Face my warband if you dare!");
		stage.say.progress.add("boss|You dare challenge my warband on open ground?");
		stage.say.progress.add("notice|{boss} batters the defenders! Keep up the assault!");
		for (int i = 0; i < phases.size(); i++)
			stage.say.phase.add("boss|Guards, crush them! Shield my advance!");
		chain.stages.add(stage);
		return chain;
	}
}
