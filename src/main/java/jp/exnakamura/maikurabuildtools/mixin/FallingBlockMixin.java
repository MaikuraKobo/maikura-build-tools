package jp.exnakamura.maikurabuildtools.mixin;

import jp.exnakamura.maikurabuildtools.MaikuraBuildToolsMod;
import net.minecraft.block.BlockState;
import net.minecraft.block.FallingBlock;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.random.Random;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(FallingBlock.class)
public class FallingBlockMixin {
    @Inject(method = "scheduledTick", at = @At("HEAD"), cancellable = true)
    private void maikurabuildtools$cancelFallingWhenFixed(BlockState state, ServerWorld world, BlockPos pos, Random random, CallbackInfo ci) {
        if (MaikuraBuildToolsMod.isFixedFallingPosition(world, pos)) {
            ci.cancel();
        }
    }
}
