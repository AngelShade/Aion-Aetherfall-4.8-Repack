package admincommands;

import static com.aionemu.gameserver.configs.main.AutoGroupConfig.*;

import com.aionemu.gameserver.model.autogroup.AutoGroupType;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SYSTEM_MESSAGE;
import com.aionemu.gameserver.services.instance.PeriodicInstanceManager;
import com.aionemu.gameserver.utils.chathandlers.AdminCommand;

/**
 * @author ViAl, Estrayl
 */
public class Instance extends AdminCommand {

	public Instance() {
		super("instance", "Activates or deactivates registration for pvp instances.", """
			<open|close> dredgion [all] - Opens/closes Dredgion matching your level (or all 3)
			<open|close> baranath - Opens/closes Baranath Dredgion (Lv 46-50, 6vs6)
			<open|close> chantra - Opens/closes Chantra Dredgion (Lv 51-55, 6vs6)
			<open|close> terath - Opens/closes Terath Dredgion (Lv 56-65, 6vs6)
			<open|close> id - Opens/closes the registration for Idgel Dome (6vs6)
			<open|close> eob - Opens/closes the registration for Engulfed Ophidan Bridge (6vs6)
			<open|close> kb - Opens/closes the registration for Kamar Battlefield (12vs12)
			<open|close> iww - Opens/closes the registration for Iron Wall Warfront (24vs24)
			""");
	}

	@Override
	public void execute(Player player, String... params) {
		if (params.length < 2) {
			sendInfo(player);
			return;
		}
		boolean allDredgions = params.length >= 3 && params[2].equalsIgnoreCase("all");
		if (params[0].equalsIgnoreCase("open"))
			openRegistration(player, params[1], allDredgions);
		else if (params[0].equalsIgnoreCase("close"))
			closeRegistration(player, params[1], allDredgions);
	}

	private void openRegistration(Player admin, String instanceName, boolean allDredgions) {
		switch (instanceName.toLowerCase()) {
			case "dredgion" -> {
				if (allDredgions) {
					openSingle(admin, SM_SYSTEM_MESSAGE.STR_MSG_INSTANCE_OPEN_IDAB1_DREADGION(), 1, DREDGION_REGISTRATION_PERIOD);
					openSingle(admin, SM_SYSTEM_MESSAGE.STR_MSG_INSTANCE_OPEN_IDDREADGION_02(), 2, DREDGION_REGISTRATION_PERIOD);
					openSingle(admin, SM_SYSTEM_MESSAGE.STR_MSG_INSTANCE_OPEN_IDDREADGION_03(), 3, DREDGION_REGISTRATION_PERIOD);
				} else {
					int maskId = dredgionMaskForLevel(admin.getLevel());
					if (maskId == 0) {
						openSingle(admin, SM_SYSTEM_MESSAGE.STR_MSG_INSTANCE_OPEN_IDAB1_DREADGION(), 1, DREDGION_REGISTRATION_PERIOD);
						openSingle(admin, SM_SYSTEM_MESSAGE.STR_MSG_INSTANCE_OPEN_IDDREADGION_02(), 2, DREDGION_REGISTRATION_PERIOD);
						openSingle(admin, SM_SYSTEM_MESSAGE.STR_MSG_INSTANCE_OPEN_IDDREADGION_03(), 3, DREDGION_REGISTRATION_PERIOD);
					} else {
						openSingle(admin, dredgionOpenMessage(maskId), maskId, DREDGION_REGISTRATION_PERIOD);
					}
				}
			}
			case "baranath" -> openSingle(admin, SM_SYSTEM_MESSAGE.STR_MSG_INSTANCE_OPEN_IDAB1_DREADGION(), 1, DREDGION_REGISTRATION_PERIOD);
			case "chantra" -> openSingle(admin, SM_SYSTEM_MESSAGE.STR_MSG_INSTANCE_OPEN_IDDREADGION_02(), 2, DREDGION_REGISTRATION_PERIOD);
			case "terath" -> openSingle(admin, SM_SYSTEM_MESSAGE.STR_MSG_INSTANCE_OPEN_IDDREADGION_03(), 3, DREDGION_REGISTRATION_PERIOD);
			case "eob" -> openSingle(admin, SM_SYSTEM_MESSAGE.STR_MSG_INSTANCE_OPEN_IDLDF5_Under_01_War(), 108, ENGULFED_OPHIDAN_BRIDGE_REGISTRATION_PERIOD);
			case "id" -> openSingle(admin, SM_SYSTEM_MESSAGE.STR_MSG_INSTANCE_OPEN_IDLDF5_Fortress_Re(), 111, IDGEL_DOME_REGISTRATION_PERIOD);
			case "iww" -> openSingle(admin, SM_SYSTEM_MESSAGE.STR_MSG_INSTANCE_OPEN_IDF5_TD_war(), 109, IRON_WALL_WARFRONT_REGISTRATION_PERIOD);
			case "kb" -> openSingle(admin, SM_SYSTEM_MESSAGE.STR_MSG_INSTANCE_OPEN_IDKamar(), 107, KAMAR_BATTLEFIELD_REGISTRATION_PERIOD);
			default -> sendInfo(admin, "No instance found for " + instanceName);
		}
	}

	private void closeRegistration(Player admin, String instanceName, boolean allDredgions) {
		switch (instanceName.toLowerCase()) {
			case "dredgion" -> {
				if (allDredgions) {
					closeSingle(admin, 1);
					closeSingle(admin, 2);
					closeSingle(admin, 3);
				} else {
					int maskId = dredgionMaskForLevel(admin.getLevel());
					if (maskId == 0) {
						closeSingle(admin, 1);
						closeSingle(admin, 2);
						closeSingle(admin, 3);
					} else {
						closeSingle(admin, maskId);
					}
				}
			}
			case "baranath" -> closeSingle(admin, 1);
			case "chantra" -> closeSingle(admin, 2);
			case "terath" -> closeSingle(admin, 3);
			case "eob" -> closeSingle(admin, 108);
			case "id" -> closeSingle(admin, 111);
			case "iww" -> closeSingle(admin, 109);
			case "kb" -> closeSingle(admin, 107);
			default -> sendInfo(admin, "No instance found for " + instanceName);
		}
	}

	private void openSingle(Player admin, SM_SYSTEM_MESSAGE openingMsg, int maskId, long registrationPeriod) {
		if (PeriodicInstanceManager.getInstance().openRegistration(openingMsg, maskId, registrationPeriod))
			sendInfo(admin, "Registration for " + AutoGroupType.getAGTByMaskId(maskId) + " is now open.");
		else
			sendInfo(admin, "Registration for " + AutoGroupType.getAGTByMaskId(maskId) + " is already open.");
	}

	private void closeSingle(Player admin, int maskId) {
		if (PeriodicInstanceManager.getInstance().closeRegistration(maskId))
			sendInfo(admin, "Registration for " + AutoGroupType.getAGTByMaskId(maskId) + " is now closed.");
		else
			sendInfo(admin, "Registration for " + AutoGroupType.getAGTByMaskId(maskId) + " is not open.");
	}

	private static int dredgionMaskForLevel(int level) {
		if (level >= 46 && level <= 50)
			return 1;
		if (level >= 51 && level <= 55)
			return 2;
		if (level >= 56 && level <= 65)
			return 3;
		return 0;
	}

	private static SM_SYSTEM_MESSAGE dredgionOpenMessage(int maskId) {
		return switch (maskId) {
			case 1 -> SM_SYSTEM_MESSAGE.STR_MSG_INSTANCE_OPEN_IDAB1_DREADGION();
			case 2 -> SM_SYSTEM_MESSAGE.STR_MSG_INSTANCE_OPEN_IDDREADGION_02();
			default -> SM_SYSTEM_MESSAGE.STR_MSG_INSTANCE_OPEN_IDDREADGION_03();
		};
	}

}
