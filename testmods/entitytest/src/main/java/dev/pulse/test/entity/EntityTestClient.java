package dev.pulse.test.entity;

import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.model.geom.builders.PartDefinition;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.ModelLayerRegistry;

public final class EntityTestClient implements ClientModInitializer {
    static final ModelLayerLocation LAYER = new ModelLayerLocation(EntityTest.ID, "main");
    static final Identifier TEXTURE = Identifier.fromNamespaceAndPath("pulse_entitytest", "textures/entity/cube_critter.png");

    @Override
    @SuppressWarnings("deprecation")
    public void onInitializeClient() {
        ModelLayerRegistry.registerModelLayer(LAYER, CritterModel::createBodyLayer);
        EntityRendererRegistry.register(EntityTest.CUBE_CRITTER, CritterRenderer::new);
        System.setProperty("pulsetest.entity.client", "true");
    }

    static final class CritterModel extends EntityModel<LivingEntityRenderState> {
        private final ModelPart body;

        CritterModel(ModelPart root) {
            super(root);
            body = root.getChild("body");
        }

        static LayerDefinition createBodyLayer() {
            MeshDefinition mesh = new MeshDefinition();
            PartDefinition root = mesh.getRoot();
            PartDefinition body = root.addOrReplaceChild("body",
                    CubeListBuilder.create().texOffs(0, 0).addBox(-6.0F, -12.0F, -6.0F, 12.0F, 12.0F, 12.0F), PartPose.offset(0.0F, 24.0F, 0.0F));
            body.addOrReplaceChild("left_eye", CubeListBuilder.create().texOffs(48, 0).addBox(-4.5F, -9.0F, -7.0F, 3.0F, 3.0F, 1.0F), PartPose.ZERO);
            body.addOrReplaceChild("right_eye", CubeListBuilder.create().texOffs(48, 0).addBox(1.5F, -9.0F, -7.0F, 3.0F, 3.0F, 1.0F), PartPose.ZERO);
            return LayerDefinition.create(mesh, 64, 32);
        }

        @Override
        public void setupAnim(LivingEntityRenderState state) {
            super.setupAnim(state);
            body.y = 24.0F - Math.abs(Mth.sin(state.ageInTicks * 0.2F)) * 2.0F;
        }
    }

    static final class CritterRenderer extends MobRenderer<CubeCritter, LivingEntityRenderState, CritterModel> {
        CritterRenderer(EntityRendererProvider.Context context) {
            super(context, new CritterModel(context.bakeLayer(LAYER)), 0.5F);
        }

        @Override
        public Identifier getTextureLocation(LivingEntityRenderState state) {
            return TEXTURE;
        }

        @Override
        public LivingEntityRenderState createRenderState() {
            return new LivingEntityRenderState();
        }
    }
}
