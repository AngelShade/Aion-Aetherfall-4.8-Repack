package com.aionemu.gameserver.services.player;

import java.nio.charset.StandardCharsets;
import com.aionemu.gameserver.model.account.Account;
import com.aionemu.gameserver.network.aion.AionConnection;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SECURITY_TOKEN;
import com.aionemu.gameserver.network.aion.serverpackets.SM_WEB_CONNECTION;
import com.aionemu.gameserver.services.WebUiConnection;

/** Refresh the client's web session when re-entering from the server selection screen. */
public final class WebSessionService {
    private WebSessionService() {}
    static String token(Account account) {
        synchronized (account) {
            if (account.getSecurityToken().isEmpty()) SecurityTokenService.generateToken(account);
            return account.getSecurityToken();
        }
    }
    public static void send(AionConnection connection) {
        Account account = connection.getAccount();
        if (account != null) {
            byte[] nativeToken = token(account).getBytes(StandardCharsets.US_ASCII);
            // The client's Broker Swap module hides Broker controls while the native Broker is retired.
            connection.sendPacket(new com.aionemu.gameserver.network.aion.serverpackets.SM_WEB_COMMAND(
                com.aionemu.gameserver.network.aion.serverpackets.SM_WEB_COMMAND.BROKER_STATE, com.aionemu.gameserver.services.BrokerService.enabled() ? 1 : 0));
            connection.sendPacket(new com.aionemu.gameserver.network.aion.serverpackets.SM_WEB_COMMAND(
                com.aionemu.gameserver.network.aion.serverpackets.SM_WEB_COMMAND.AION2_SKILLS_STATE,
                com.aionemu.gameserver.configs.main.CustomConfig.ENABLE_AION2_SKILLS ? 1 : 0));
            connection.sendPacket(new SM_WEB_CONNECTION(nativeToken, WebUiConnection.describe(connection)));
            connection.sendPacket(new SM_SECURITY_TOKEN(nativeToken));
        }
    }
}
