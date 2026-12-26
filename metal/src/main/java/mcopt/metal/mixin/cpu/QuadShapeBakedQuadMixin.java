package mcopt.metal.mixin.cpu;

import mcopt.metal.cpu.QuadShape;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * -Dmcopt.cpu.quadShape=true: a quad's bounds and shape flags, worked out once when it is made (QuadShape). Written in the constructor and
 * never again, published with the quad as its own final fields are. A quad without material info is a fluid's face, made anew for every
 * face of every section meshed since 26.4 and lit without its shape: worked out only if the game's lighter is given one after all.
 *
 * @relies BakedQuad.<init> only from FaceBakery.bakeQuad, FluidRenderer.addFace: models' quads are made once, as they load; fluids' at every
 *     meshing
 * @relies net.minecraft.client.renderer.block.FluidRenderer.addFace: its quads have no material info
 */
@Mixin(BakedQuad.class)
abstract class QuadShapeBakedQuadMixin implements QuadShape.Holder {
	@Shadow @Final private Vector3fc position0;
	@Shadow @Final private Vector3fc position1;
	@Shadow @Final private Vector3fc position2;
	@Shadow @Final private Vector3fc position3;
	@Shadow @Final private Direction direction;
	@Shadow @Final private BakedQuad.MaterialInfo materialInfo;

	@Unique private float mcopt$minX, mcopt$minY, mcopt$minZ, mcopt$maxX, mcopt$maxY, mcopt$maxZ;
	@Unique private int mcopt$shapeFlags;

	@Inject(method = "<init>", at = @At("TAIL"))
	private void mcopt$shape(CallbackInfo ci) {
		if (this.materialInfo != null) this.mcopt$workOut();
		else this.mcopt$shapeFlags = QuadShape.LATER;
	}

	@Override
	public void mcopt$workOut() {
		// BlockModelLighter.prepareQuadShape's loop: same start values, corners 0..3
		float minX = 32.0F, minY = 32.0F, minZ = 32.0F, maxX = -32.0F, maxY = -32.0F, maxZ = -32.0F;
		Vector3fc[] corners = {this.position0, this.position1, this.position2, this.position3};
		for (Vector3fc position : corners) {
			float x = position.x(), y = position.y(), z = position.z();
			minX = Math.min(minX, x);
			minY = Math.min(minY, y);
			minZ = Math.min(minZ, z);
			maxX = Math.max(maxX, x);
			maxY = Math.max(maxY, y);
			maxZ = Math.max(maxZ, z);
		}
		this.mcopt$minX = minX;
		this.mcopt$minY = minY;
		this.mcopt$minZ = minZ;
		this.mcopt$maxX = maxX;
		this.mcopt$maxY = maxY;
		this.mcopt$maxZ = maxZ;
		this.mcopt$shapeFlags = QuadShape.flags(this.direction.ordinal(), minX, minY, minZ, maxX, maxY, maxZ);
	}

	@Override public float mcopt$minX() { return this.mcopt$minX; }
	@Override public float mcopt$minY() { return this.mcopt$minY; }
	@Override public float mcopt$minZ() { return this.mcopt$minZ; }
	@Override public float mcopt$maxX() { return this.mcopt$maxX; }
	@Override public float mcopt$maxY() { return this.mcopt$maxY; }
	@Override public float mcopt$maxZ() { return this.mcopt$maxZ; }
	@Override public int mcopt$shapeFlags() { return this.mcopt$shapeFlags; }
}
