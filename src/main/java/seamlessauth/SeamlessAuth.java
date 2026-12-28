package seamlessauth;

import com.mojang.logging.LogUtils;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import org.slf4j.Logger;
import seamlessauth.net.Network;
import seamlessauth.server.ServerAuth;
import seamlessauth.server.ServerConfig;

@Mod(SeamlessAuth.MOD_ID)
public final class SeamlessAuth {
    public static final String MOD_ID = "seamlessauth";
    public static final Logger LOGGER = LogUtils.getLogger();

    public SeamlessAuth() {
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, ServerConfig.SPEC, "seamlessauth-server.toml");
        Network.register();
        MinecraftForge.EVENT_BUS.register(ServerAuth.INSTANCE);
        // The client half registers itself through @Mod.EventBusSubscriber in ClientAuth.
    }
}
