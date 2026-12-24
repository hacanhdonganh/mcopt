package mcopt.metal.mixin.cpu;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.List;
import mcopt.metal.cpu.ParticleMove;
import net.minecraft.client.particle.Particle;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** -Dmcopt.cpu.particleMove=true: see ParticleMove. */
@Mixin(Particle.class)
abstract class ParticleMoveMixin {
	@WrapOperation(method = "move", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;collideBoundingBox(Lnet/minecraft/world/phys/shapes/CollisionContext;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Lnet/minecraft/world/level/Level;Ljava/util/List;)Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 mcopt$free(CollisionContext context, Vec3 move, AABB box, Level level, List<VoxelShape> shapes, Operation<Vec3> game) {
		return shapes.isEmpty() && ParticleMove.free(level, box, move) ? move : game.call(context, move, box, level, shapes);
	}
}
