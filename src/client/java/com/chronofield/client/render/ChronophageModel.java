package com.chronofield.client.render;

import com.chronofield.registry.ModRegistry;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeDeformation;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.model.geom.builders.PartDefinition;
import net.minecraft.util.Mth;

/**
 * Enderman-scale (~2.9 blocks tall) faceless horror stalker model for the Chronophage.
 * Features a hunched posture, gaunt drooping arms with glowing amethyst-rune shackles,
 * tattered void coattails, a recessed chest hourglass core, rear obsidian crown shards,
 * and a completely blank pitch-black front face (no eyes, no mouth, no back clock halo).
 */
public class ChronophageModel extends EntityModel<ChronophageRenderer.ChronophageRenderState> {
    public static final ModelLayerLocation LAYER = new ModelLayerLocation(ModRegistry.id("chronophage"), "main");

    private static final float DEG = Mth.DEG_TO_RAD;

    private final ModelPart bodyRoot;
    private final ModelPart rightLeg;
    private final ModelPart rightShin;
    private final ModelPart leftLeg;
    private final ModelPart leftShin;
    private final ModelPart lowerTorso;
    private final ModelPart upperTorso;
    private final ModelPart neck;
    private final ModelPart head;
    private final ModelPart rightArm;
    private final ModelPart rightForearm;
    private final ModelPart leftArm;
    private final ModelPart leftForearm;
    private final ModelPart coatBackL;
    private final ModelPart coatBackR;
    private final ModelPart coatBackC;
    private final ModelPart coatSideL;
    private final ModelPart coatSideR;

    public ChronophageModel(ModelPart root) {
        super(root);
        this.bodyRoot = root.getChild("root");
        this.rightLeg = this.bodyRoot.getChild("right_leg");
        this.rightShin = this.rightLeg.getChild("right_shin");
        this.leftLeg = this.bodyRoot.getChild("left_leg");
        this.leftShin = this.leftLeg.getChild("left_shin");
        this.lowerTorso = this.bodyRoot.getChild("lower_torso");
        this.upperTorso = this.lowerTorso.getChild("upper_torso");
        this.neck = this.upperTorso.getChild("neck");
        this.head = this.neck.getChild("head");
        this.rightArm = this.upperTorso.getChild("right_arm");
        this.rightForearm = this.rightArm.getChild("right_forearm");
        this.leftArm = this.upperTorso.getChild("left_arm");
        this.leftForearm = this.leftArm.getChild("left_forearm");
        this.coatBackL = this.bodyRoot.getChild("coat_back_l");
        this.coatBackR = this.bodyRoot.getChild("coat_back_r");
        this.coatBackC = this.bodyRoot.getChild("coat_back_c");
        this.coatSideL = this.bodyRoot.getChild("coat_side_l");
        this.coatSideR = this.bodyRoot.getChild("coat_side_r");
    }

    public static LayerDefinition createBodyLayer() {
        MeshDefinition mesh = new MeshDefinition();
        PartDefinition meshRoot = mesh.getRoot();

        // Blockbench pivot (0, 22.8, 0) -> Minecraft Y = 24.0 - 22.8 = 1.2f
        PartDefinition root = meshRoot.addOrReplaceChild(
                "root",
                CubeListBuilder.create()
                        // pelvis: (-3.8, 21.8, -1.9) .. (3.8, 25.0, 2.1)
                        .texOffs(48, 20).addBox(-3.8f, -2.2f, -1.9f, 7.6f, 3.2f, 4.0f),
                PartPose.offset(0.0f, 1.2f, 0.0f)
        );

        // Tattered void coattails drooping from pelvis
        root.addOrReplaceChild(
                "coat_back_l",
                CubeListBuilder.create().texOffs(0, 48).addBox(-1.3f, 0.0f, -0.4f, 2.6f, 10.8f, 1.0f),
                PartPose.offsetAndRotation(-2.3f, 0.0f, 2.0f, -10.0f * DEG, 0.0f, 4.0f * DEG)
        );
        root.addOrReplaceChild(
                "coat_back_r",
                CubeListBuilder.create().texOffs(0, 48).addBox(-1.3f, 0.0f, -0.4f, 2.6f, 12.0f, 1.0f),
                PartPose.offsetAndRotation(2.3f, 0.0f, 2.0f, -12.0f * DEG, 0.0f, -4.0f * DEG)
        );
        root.addOrReplaceChild(
                "coat_back_c",
                CubeListBuilder.create().texOffs(0, 48).addBox(-1.1f, 0.0f, -0.4f, 2.2f, 9.8f, 1.0f),
                PartPose.offsetAndRotation(0.0f, 0.0f, 2.1f, -14.0f * DEG, 0.0f, -1.0f * DEG)
        );
        root.addOrReplaceChild(
                "coat_side_l",
                CubeListBuilder.create().texOffs(0, 48).addBox(-0.4f, 0.3f, -1.1f, 1.0f, 8.3f, 2.2f),
                PartPose.offsetAndRotation(-3.9f, 0.3f, 0.1f, -5.0f * DEG, 0.0f, 7.0f * DEG)
        );
        root.addOrReplaceChild(
                "coat_side_r",
                CubeListBuilder.create().texOffs(0, 48).addBox(-0.4f, 0.3f, -1.1f, 1.0f, 9.0f, 2.2f),
                PartPose.offsetAndRotation(3.9f, 0.3f, 0.1f, -6.0f * DEG, 0.0f, -8.0f * DEG)
        );

        // Right leg: BB pivot (-2.4, 23.0, 0.2), rot (-4, 2, -2) -> MC rot (+4, +2, +2)
        PartDefinition rightLeg = root.addOrReplaceChild(
                "right_leg",
                CubeListBuilder.create()
                        .texOffs(48, 20).addBox(-1.4f, -0.2f, -1.4f, 2.8f, 11.7f, 2.8f),
                PartPose.offsetAndRotation(-2.4f, -0.2f, 0.2f, 4.0f * DEG, 2.0f * DEG, 2.0f * DEG)
        );
        rightLeg.addOrReplaceChild(
                "right_shin",
                CubeListBuilder.create()
                        .texOffs(0, 20).addBox(-1.1f, -0.3f, -1.1f, 2.2f, 11.8f, 2.2f)
                        .texOffs(40, 48).addBox(-1.5f, 7.7f, -1.5f, 3.0f, 2.0f, 3.0f, new CubeDeformation(-0.15f))
                        .texOffs(0, 20).addBox(-1.2f, 10.1f, -2.2f, 2.4f, 1.4f, 3.3f),
                PartPose.offsetAndRotation(0.0f, 11.5f, 0.0f, -7.0f * DEG, 0.0f, 0.0f)
        );

        // Left leg: BB pivot (2.4, 23.0, 0.2), rot (-6, -3, 2) -> MC rot (+6, -3, -2)
        PartDefinition leftLeg = root.addOrReplaceChild(
                "left_leg",
                CubeListBuilder.create()
                        .texOffs(48, 20).addBox(-1.4f, -0.2f, -1.4f, 2.8f, 11.7f, 2.8f),
                PartPose.offsetAndRotation(2.4f, -0.2f, 0.2f, 6.0f * DEG, -3.0f * DEG, -2.0f * DEG)
        );
        leftLeg.addOrReplaceChild(
                "left_shin",
                CubeListBuilder.create()
                        .texOffs(0, 20).addBox(-1.1f, -0.3f, -1.1f, 2.2f, 11.8f, 2.2f)
                        .texOffs(40, 48).addBox(-1.5f, 7.7f, -1.5f, 3.0f, 2.0f, 3.0f, new CubeDeformation(-0.15f))
                        .texOffs(0, 20).addBox(-1.2f, 10.1f, -2.2f, 2.4f, 1.4f, 3.3f),
                PartPose.offsetAndRotation(0.0f, 11.5f, 0.0f, -9.0f * DEG, 0.0f, 0.0f)
        );

        // Lower torso: BB pivot (0, 24.2, 0), rot (-10, 0, 0) -> MC rot (+10, 0, 0) (forward hunch!)
        PartDefinition lowerTorso = root.addOrReplaceChild(
                "lower_torso",
                CubeListBuilder.create()
                        .texOffs(0, 20).addBox(-2.8f, -5.6f, -1.6f, 5.6f, 5.8f, 3.6f)
                        .texOffs(48, 20).addBox(-0.75f, -4.3f, 1.7f, 1.5f, 3.0f, 1.1f),
                PartPose.offsetAndRotation(0.0f, -1.4f, 0.0f, 10.0f * DEG, 0.0f, 0.0f)
        );

        // Upper torso: BB pivot (0, 29.2, 0), rot (-14, 0, 0) -> MC rot (+14, 0, 0) (forward hunch!)
        PartDefinition upperTorso = lowerTorso.addOrReplaceChild(
                "upper_torso",
                CubeListBuilder.create()
                        // Core back & collar & hunch
                        .texOffs(0, 20).addBox(-4.4f, -9.4f, 0.4f, 8.8f, 9.4f, 2.5f)
                        .texOffs(48, 20).addBox(-4.8f, -10.0f, -2.6f, 9.6f, 2.4f, 5.4f)
                        .texOffs(0, 20).addBox(-3.2f, -11.2f, 0.6f, 6.4f, 2.6f, 3.0f)
                        // Ribcage walls framing recessed hourglass cavity
                        .texOffs(32, 0).addBox(1.4f, -9.4f, -2.5f, 3.2f, 9.4f, 3.3f)
                        .texOffs(32, 0).addBox(-4.6f, -9.4f, -2.5f, 3.2f, 9.4f, 3.3f)
                        // Protruding spine vertebrae
                        .texOffs(48, 20).addBox(-0.8f, -3.1f, 2.6f, 1.6f, 1.5f, 1.2f)
                        .texOffs(48, 20).addBox(-0.8f, -5.7f, 2.6f, 1.6f, 1.5f, 1.4f)
                        .texOffs(48, 20).addBox(-0.8f, -8.4f, 2.5f, 1.6f, 1.6f, 1.6f)
                        // Recessed chest hourglass frame (tarnished gold)
                        .texOffs(0, 68).addBox(-2.0f, -7.6f, -2.6f, 4.0f, 1.2f, 2.9f)
                        .texOffs(0, 68).addBox(-2.0f, -2.2f, -2.6f, 4.0f, 1.2f, 2.9f)
                        .texOffs(0, 68).addBox(1.4f, -6.6f, -2.4f, 0.6f, 4.6f, 0.6f)
                        .texOffs(0, 68).addBox(-2.0f, -6.6f, -2.4f, 0.6f, 4.6f, 0.6f)
                        // Glowing hourglass sand bulbs & amethyst waist (matched on chronophage_emissive.png)
                        .texOffs(28, 68).addBox(-1.2f, -6.5f, -2.0f, 2.4f, 1.9f, 1.8f)
                        .texOffs(52, 68).addBox(-0.55f, -4.9f, -1.5f, 1.1f, 1.0f, 1.0f)
                        .texOffs(28, 68).addBox(-1.2f, -4.0f, -2.0f, 2.4f, 2.0f, 1.8f),
                PartPose.offsetAndRotation(0.0f, -5.0f, 0.0f, 14.0f * DEG, 0.0f, 0.0f)
        );

        // Neck: BB pivot (0, 38.6, 0), rot (-8, 0, 0) -> MC rot (+8, 0, 0)
        PartDefinition neck = upperTorso.addOrReplaceChild(
                "neck",
                CubeListBuilder.create()
                        .texOffs(0, 20).addBox(-1.35f, -2.6f, -1.3f, 2.7f, 3.0f, 2.6f),
                PartPose.offsetAndRotation(0.0f, -9.4f, 0.0f, 8.0f * DEG, 0.0f, 0.0f)
        );

        // Faceless head: BB pivot (0, 40.6, -0.6), rot (8, -2, 5) -> MC rot (-8, -2, -5)
        PartDefinition head = neck.addOrReplaceChild(
                "head",
                CubeListBuilder.create()
                        // Exact 7x9x7 box for crisp featureless void north face
                        .texOffs(0, 0).addBox(-3.5f, -9.0f, -3.5f, 7.0f, 9.0f, 7.0f),
                PartPose.offsetAndRotation(0.0f, -2.0f, -0.6f, -8.0f * DEG, -2.0f * DEG, -5.0f * DEG)
        );

        // Rear-only matte obsidian crown shards (front face stays 100% blank void)
        head.addOrReplaceChild(
                "crown_c",
                CubeListBuilder.create().texOffs(20, 48).addBox(-1.0f, -4.3f, -0.9f, 2.0f, 4.4f, 2.2f),
                PartPose.offsetAndRotation(0.0f, -8.0f, 2.6f, -32.0f * DEG, 0.0f, 0.0f)
        );
        head.addOrReplaceChild(
                "crown_l",
                CubeListBuilder.create().texOffs(20, 48).addBox(-0.9f, -3.6f, -0.8f, 1.8f, 3.8f, 1.9f),
                PartPose.offsetAndRotation(-2.0f, -7.5f, 2.6f, -28.0f * DEG, -10.0f * DEG, 18.0f * DEG)
        );
        head.addOrReplaceChild(
                "crown_r",
                CubeListBuilder.create().texOffs(20, 48).addBox(-0.9f, -3.4f, -0.8f, 1.8f, 3.6f, 1.9f),
                PartPose.offsetAndRotation(2.0f, -7.5f, 2.6f, -30.0f * DEG, 10.0f * DEG, -17.0f * DEG)
        );

        // Gaunt drooping arms with tarnished gold/amethyst shackles & claws
        addArm(upperTorso, "right", -1);
        addArm(upperTorso, "left", 1);

        return LayerDefinition.create(mesh, 128, 128);
    }

    private static void addArm(PartDefinition upperTorso, String side, int sign) {
        // BB shoulder pivot (sign * 5.65, 37.8, -0.4), rot (11, sign * 4, sign * 5)
        // MC offset (sign * 5.65, -8.6, -0.4), MC rot (-11, sign * 4, -sign * 5)
        PartDefinition arm = upperTorso.addOrReplaceChild(
                side + "_arm",
                CubeListBuilder.create()
                        .texOffs(48, 20).addBox(-1.5f, -1.4f, -1.4f, 3.0f, 3.0f, 3.2f)
                        .texOffs(0, 20).addBox(-1.15f, 0.3f, -0.75f, 2.3f, 13.0f, 2.3f),
                PartPose.offsetAndRotation(
                        sign * 5.65f, -8.6f, -0.4f,
                        -11.0f * DEG, sign * 4.0f * DEG, -sign * 5.0f * DEG
                )
        );

        // BB forearm pivot (sign * 5.65, 24.6, 0.0), rot (10, 0, -sign * 4)
        // MC offset (0, 13.2, 0.4), MC rot (-10, 0, sign * 4)
        PartDefinition forearm = arm.addOrReplaceChild(
                side + "_forearm",
                CubeListBuilder.create()
                        .texOffs(0, 20).addBox(-0.95f, -0.2f, -0.95f, 1.9f, 12.6f, 1.9f)
                        // Glowing amethyst-rune temporal shackle cuff (matched on chronophage_emissive.png)
                        .texOffs(72, 68).addBox(-1.5f, 9.0f, -1.5f, 3.0f, 2.0f, 3.0f, new CubeDeformation(-0.05f))
                        // Gaunt palm
                        .texOffs(0, 20).addBox(-1.1f, 12.2f, -0.9f, 2.2f, 2.2f, 1.8f),
                PartPose.offsetAndRotation(0.0f, 13.2f, 0.4f, -10.0f * DEG, 0.0f, sign * 4.0f * DEG)
        );

        // 3 long drooping horror claws
        forearm.addOrReplaceChild(
                side + "_claw_1",
                CubeListBuilder.create().texOffs(60, 48).addBox(-0.35f, 0.0f, -0.45f, 0.8f, 5.2f, 0.8f),
                PartPose.offsetAndRotation(-0.7f, 14.2f, 0.0f, -10.0f * DEG, 0.0f, 6.0f * DEG)
        );
        forearm.addOrReplaceChild(
                side + "_claw_2",
                CubeListBuilder.create().texOffs(60, 48).addBox(-0.35f, 0.0f, -0.45f, 0.8f, 6.2f, 0.85f),
                PartPose.offsetAndRotation(0.05f, 14.2f, -0.15f, -14.0f * DEG, 0.0f, 0.0f)
        );
        forearm.addOrReplaceChild(
                side + "_claw_3",
                CubeListBuilder.create().texOffs(60, 48).addBox(-0.35f, 0.0f, -0.4f, 0.8f, 4.6f, 0.75f),
                PartPose.offsetAndRotation(0.7f, 14.2f, 0.0f, -8.0f * DEG, 0.0f, -7.0f * DEG)
        );
    }

    @Override
    public void setupAnim(ChronophageRenderer.ChronophageRenderState state) {
        this.root().getAllParts().forEach(ModelPart::resetPose);

        if (state.frozenInStasis) {
            // Visually lock solid when frozen in Stasis outside its field boundary
            return;
        }

        float age = state.ageInTicks;
        float walkPos = state.walkAnimationPos;
        float walkSpeed = Math.min(1.0f, state.walkAnimationSpeed);

        // Eerie horror head look + subtle unsettling tilt twitch
        float headYaw = Math.clamp(state.yRot, -55.0f, 55.0f) * DEG * 0.85f;
        float headPitch = Math.clamp(state.xRot, -35.0f, 35.0f) * DEG * 0.7f;
        this.head.yRot += headYaw;
        this.head.xRot += headPitch;
        this.head.zRot += Mth.sin(age * 0.045f) * 0.09f;

        // Subtle idle hunched breathing
        float breath = Mth.sin(age * 0.06f);
        this.upperTorso.xRot += breath * 0.03f;
        this.neck.xRot -= breath * 0.02f;

        // Long eerie Enderman-like stalking stride
        float stride = Mth.cos(walkPos * 0.62f) * 0.68f * walkSpeed;
        this.rightLeg.xRot += stride;
        this.leftLeg.xRot -= stride;
        this.rightShin.xRot += Math.max(0.0f, Mth.sin(walkPos * 0.62f) * 0.45f) * walkSpeed;
        this.leftShin.xRot += Math.max(0.0f, Mth.sin(walkPos * 0.62f + Mth.PI) * 0.45f) * walkSpeed;

        // Subtle torso bob while stalking
        this.bodyRoot.y += Math.abs(Mth.sin(walkPos * 0.62f)) * 0.8f * walkSpeed;
        this.lowerTorso.yRot += Mth.cos(walkPos * 0.62f) * 0.06f * walkSpeed;

        // Heavy drooping arm pendulum swing + lagging forearm sway
        float armIdle = Mth.sin(age * 0.05f) * 0.045f;
        this.rightArm.xRot += -stride * 0.52f + armIdle;
        this.leftArm.xRot += stride * 0.52f - armIdle;
        this.rightArm.zRot += 0.04f + Mth.cos(age * 0.035f) * 0.03f;
        this.leftArm.zRot -= 0.04f + Mth.cos(age * 0.035f) * 0.03f;

        this.rightForearm.xRot += Math.min(0.0f, -stride * 0.28f) + Mth.sin(age * 0.05f - 0.8f) * 0.03f;
        this.leftForearm.xRot += Math.min(0.0f, stride * 0.28f) - Mth.sin(age * 0.05f - 0.8f) * 0.03f;

        // Simple melee attack arm swipe
        if (state.swingAnim > 0.0f) {
            float swing = Mth.sin(state.swingAnim * Mth.PI);
            float snap = Mth.sin((1.0f - (1.0f - state.swingAnim) * (1.0f - state.swingAnim)) * Mth.PI);
            this.rightArm.xRot -= snap * 1.35f;
            this.rightArm.yRot += swing * 0.35f;
            this.rightForearm.xRot -= swing * 0.55f;
            this.leftArm.xRot -= swing * 0.35f;
            this.upperTorso.yRot -= swing * 0.18f;
        }

        // Tattered void coattail flutter
        float tailWave = Mth.sin(age * 0.08f) * 0.06f + walkSpeed * 0.16f;
        this.coatBackL.xRot -= tailWave * 0.9f;
        this.coatBackR.xRot -= tailWave * 1.1f;
        this.coatBackC.xRot -= tailWave * 1.0f;
        this.coatSideL.zRot += tailWave * 0.45f;
        this.coatSideR.zRot -= tailWave * 0.45f;
    }
}
