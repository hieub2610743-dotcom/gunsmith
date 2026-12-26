package com.example.matchlock_mod;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricEntityTypeBuilder;
import net.minecraft.client.item.TooltipContext;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityDimensions;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.FlyingItemEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemGroups;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.TypedActionResult;
import net.minecraft.util.UseAction;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Matchlock Mod - Phiên bản Minecraft 1.20.1 (Fabric Loader + Fabric API, Yarn mappings, Java 17).
 *
 * Thông số:
 * - Sát thương gốc: 20 damage (10 tim)
 * - Độ bền: 250 (giống đồ sắt), enchantability = 14, sửa bằng phôi sắt (iron_ingot)
 * - Đường đạn: không độ rơi (không trọng lực, không cản gió), bay thẳng tối đa 3s (~120 block)
 * - Thời gian nạp đạn cơ bản: 5.0s (100 tick), Quick Charge giảm 0.25s/cấp (tối thiểu 4.25s / 85 tick)
 * - Enchant hỗ trợ: Power, Quick Charge, Piercing (qua Mixin), Unbreaking, Mending (mặc định vì có độ bền)
 */
public class MatchlockMod implements ModInitializer {
    public static final String MOD_ID = "matchlock_mod";
    private static final String LOADED_NBT_KEY = "Loaded";

    // =========================================================================
    // 1. ITEMS (Đạn đồng & Súng hỏa mai)
    // =========================================================================
    public static final Item COPPER_CARTRIDGE = Registry.register(
        Registries.ITEM,
        new Identifier(MOD_ID, "copper_cartridge"),
        new Item(new Item.Settings())
    );

    public static final Item MATCHLOCK_MUSKET = Registry.register(
        Registries.ITEM,
        new Identifier(MOD_ID, "matchlock_musket"),
        new MatchlockMusketItem(new Item.Settings()
            .maxCount(1)
            .maxDamage(250) // Độ bền giống đồ sắt
        )
    );

    // =========================================================================
    // 2. ENTITY (Thực thể viên đạn đồng)
    // =========================================================================
    public static final EntityType<CopperAmmoEntity> COPPER_AMMO = Registry.register(
        Registries.ENTITY_TYPE,
        new Identifier(MOD_ID, "copper_ammo"),
        FabricEntityTypeBuilder.<CopperAmmoEntity>create(SpawnGroup.MISC, CopperAmmoEntity::new)
            .dimensions(EntityDimensions.fixed(0.25f, 0.25f))
            .trackRangeChunks(8)
            .trackedUpdateRate(1)
            .build()
    );

    @Override
    public void onInitialize() {
        // Đưa súng hỏa mai và đạn đồng vào tab Combat trong chế độ Sáng tạo
        ItemGroupEvents.modifyEntriesEvent(ItemGroups.COMBAT).register(entries -> {
            entries.add(MATCHLOCK_MUSKET);
            entries.add(COPPER_CARTRIDGE);
        });
    }

    // =========================================================================
    // 3. LỚP THỰC THỂ ĐẠN ĐỒNG (Không độ rơi, hỗ trợ Piercing & FlyingItemEntityRenderer)
    // =========================================================================
    public static class CopperAmmoEntity extends PersistentProjectileEntity implements FlyingItemEntity {
        private static final int MAX_AGE_TICKS = 60; // Bay tối đa 3 giây (~120 block)
        private float bulletDamage = 20.0f;
        private int pierceLevel = 0;
        private final Set<Integer> piercedEntities = new HashSet<>();
        private Vec3d fixedVelocity = Vec3d.ZERO;

        public CopperAmmoEntity(EntityType<? extends CopperAmmoEntity> type, World world) {
            super(type, world);
            this.pickupType = PickupPermission.DISALLOWED;
            this.setNoGravity(true);
        }

        public CopperAmmoEntity(World world, LivingEntity owner, float damage, int pierceLevel) {
            super(COPPER_AMMO, owner, world);
            this.pickupType = PickupPermission.DISALLOWED;
            this.bulletDamage = damage;
            this.pierceLevel = Math.max(0, pierceLevel);
            this.setPierceLevel((byte) Math.min(Byte.MAX_VALUE, this.pierceLevel));
            this.setNoGravity(true);
        }

        @Override
        public ItemStack getStack() {
            return new ItemStack(COPPER_CARTRIDGE);
        }

        @Override
        protected ItemStack asItemStack() {
            return new ItemStack(COPPER_CARTRIDGE);
        }

        @Override
        public byte getPierceLevel() {
            // Khi > 0, LivingEntity tự động cho đạn xuyên qua khiên như nỏ gốc
            return (byte) Math.min(Byte.MAX_VALUE, this.pierceLevel);
        }

        @Override
        protected boolean canHit(Entity entity) {
            // Bỏ qua các mục tiêu viên đạn này đã xuyên qua trước đó
            return super.canHit(entity) && !this.piercedEntities.contains(entity.getId());
        }

        @Override
        public void setVelocity(Vec3d velocity) {
            super.setVelocity(velocity);
            this.fixedVelocity = velocity;
        }

        @Override
        public void tick() {
            Vec3d prevVel = this.fixedVelocity.lengthSquared() > 0 ? this.fixedVelocity : this.getVelocity();
            super.tick();

            if (!this.isRemoved() && !this.inGround && prevVel.lengthSquared() > 0) {
                // Chống lực cản không khí (0.99F) và nước làm đạn chậm dần
                this.setVelocity(prevVel);
            }
            if (this.age >= MAX_AGE_TICKS) {
                this.discard();
            }
        }

        @Override
        protected void onEntityHit(EntityHitResult entityHitResult) {
            Entity target = entityHitResult.getEntity();
            if (this.piercedEntities.contains(target.getId())) {
                return;
            }
            this.piercedEntities.add(target.getId());

            if (!this.getWorld().isClient) {
                Entity owner = this.getOwner();
                DamageSource source = this.getDamageSources().arrow(this, owner != null ? owner : this);
                if (target.damage(source, this.bulletDamage)) {
                    this.playSound(SoundEvents.BLOCK_COPPER_HIT, 0.8f, 1.4f);
                }

                // Trúng đủ (pierceLevel + 1) mục tiêu thì hủy đạn
                if (this.piercedEntities.size() > this.pierceLevel) {
                    this.discard();
                }
            }
        }

        @Override
        protected void onBlockHit(BlockHitResult blockHitResult) {
            if (!this.getWorld().isClient) {
                this.playSound(SoundEvents.BLOCK_COPPER_HIT, 0.6f, 1.1f);
                this.discard(); // Chạm khối thì biến mất, không cắm như mũi tên
            }
        }

        @Override
        public void writeCustomDataToNbt(NbtCompound nbt) {
            super.writeCustomDataToNbt(nbt);
            nbt.putFloat("BulletDamage", this.bulletDamage);
            nbt.putInt("PierceLevel", this.pierceLevel);
            nbt.putDouble("VelX", this.fixedVelocity.x);
            nbt.putDouble("VelY", this.fixedVelocity.y);
            nbt.putDouble("VelZ", this.fixedVelocity.z);
        }

        @Override
        public void readCustomDataFromNbt(NbtCompound nbt) {
            super.readCustomDataFromNbt(nbt);
            if (nbt.contains("BulletDamage")) {
                this.bulletDamage = nbt.getFloat("BulletDamage");
            }
            if (nbt.contains("PierceLevel")) {
                this.pierceLevel = Math.max(0, nbt.getInt("PierceLevel"));
                this.setPierceLevel((byte) Math.min(Byte.MAX_VALUE, this.pierceLevel));
            }
            if (nbt.contains("VelX") && nbt.contains("VelY") && nbt.contains("VelZ")) {
                this.fixedVelocity = new Vec3d(
                    nbt.getDouble("VelX"),
                    nbt.getDouble("VelY"),
                    nbt.getDouble("VelZ")
                );
            }
        }
    }

    // =========================================================================
    // 4. LỚP VẬT PHẨM SÚNG HỎA MAI
    // =========================================================================
    public static class MatchlockMusketItem extends Item {
        private static final float BASE_DAMAGE = 20.0f;
        private static final int BASE_RELOAD_TICKS = 100; // 5.0 giây (20 tick/giây)
        private static final int MIN_RELOAD_TICKS = 85;   // Giới hạn thấp nhất 4.25 giây (Quick Charge III)
        private static final float BULLET_SPEED = 4.0f;   // 4 block/tick (~80 block/giây)
        private static final int SHOT_COOLDOWN_TICKS = 10;

        public MatchlockMusketItem(Settings settings) {
            super(settings);
        }

        public static boolean isLoaded(ItemStack stack) {
            return stack.hasNbt() && stack.getNbt().getBoolean(LOADED_NBT_KEY);
        }

        public static void setLoaded(ItemStack stack, boolean loaded) {
            stack.getOrCreateNbt().putBoolean(LOADED_NBT_KEY, loaded);
        }

        private static int getReloadTicks(ItemStack stack) {
            int quickCharge = EnchantmentHelper.getLevel(Enchantments.QUICK_CHARGE, stack);
            return Math.max(MIN_RELOAD_TICKS, BASE_RELOAD_TICKS - (quickCharge * 5));
        }

        private static float getShotDamage(ItemStack stack) {
            int power = EnchantmentHelper.getLevel(Enchantments.POWER, stack);
            if (power <= 0) {
                return BASE_DAMAGE;
            }
            // Tăng theo % giống cung: +25% * (cấp + 1)
            return BASE_DAMAGE * (1.0f + 0.25f * (power + 1));
        }

        @Override
        public int getEnchantability() {
            return 14; // Tương đương công cụ sắt
        }

        @Override
        public boolean canRepair(ItemStack stack, ItemStack ingredient) {
            return ingredient.isOf(Items.IRON_INGOT);
        }

        @Override
        public UseAction getUseAction(ItemStack stack) {
            return UseAction.CROSSBOW;
        }

        @Override
        public int getMaxUseTime(ItemStack stack) {
            return 72000;
        }

        @Override
        public TypedActionResult<ItemStack> use(World world, PlayerEntity user, Hand hand) {
            ItemStack stack = user.getStackInHand(hand);

            if (isLoaded(stack)) {
                fireMusket(world, user, hand, stack);
                return TypedActionResult.success(stack, world.isClient());
            }

            if (user.getAbilities().creativeMode || hasAmmo(user)) {
                user.setCurrentHand(hand);
                world.playSound(null, user.getX(), user.getY(), user.getZ(),
                    SoundEvents.ITEM_CROSSBOW_LOADING_START, SoundCategory.PLAYERS, 0.8f, 0.85f);
                return TypedActionResult.consume(stack);
            }

            world.playSound(null, user.getX(), user.getY(), user.getZ(),
                SoundEvents.BLOCK_DISPENSER_FAIL, SoundCategory.PLAYERS, 0.6f, 1.4f);
            return TypedActionResult.fail(stack);
        }

        @Override
        public void usageTick(World world, LivingEntity user, ItemStack stack, int remainingUseTicks) {
            if (!(user instanceof PlayerEntity player) || isLoaded(stack)) {
                return;
            }

            int elapsed = this.getMaxUseTime(stack) - remainingUseTicks;
            int needed = getReloadTicks(stack);

            if (!world.isClient && elapsed == needed / 2) {
                world.playSound(null, player.getX(), player.getY(), player.getZ(),
                    SoundEvents.ITEM_CROSSBOW_LOADING_MIDDLE, SoundCategory.PLAYERS, 0.8f, 0.9f);
            }

            if (!world.isClient && elapsed >= needed) {
                if (player.getAbilities().creativeMode || consumeOneAmmo(player)) {
                    setLoaded(stack, true);
                    world.playSound(null, player.getX(), player.getY(), player.getZ(),
                        SoundEvents.ITEM_CROSSBOW_LOADING_END, SoundCategory.PLAYERS, 1.0f, 1.0f);
                }
                player.stopUsingItem();
            }
        }

        private void fireMusket(World world, PlayerEntity user, Hand hand, ItemStack stack) {
            Vec3d look = user.getRotationVector();

            if (!world.isClient) {
                float damage = getShotDamage(stack);
                int pierceLevel = EnchantmentHelper.getLevel(Enchantments.PIERCING, stack);
                CopperAmmoEntity ammo = new CopperAmmoEntity(world, user, damage, pierceLevel);
                ammo.setPosition(
                    user.getX() + look.x * 0.6,
                    user.getEyeY() - 0.1 + look.y * 0.6,
                    user.getZ() + look.z * 0.6
                );
                // Đổi 0.5f thành 0.0f nếu muốn đạn bay chính xác tuyệt đối 100% theo tâm ngắm
                ammo.setVelocity(user, user.getPitch(), user.getYaw(), 0.0f, BULLET_SPEED, 0.5f);
                world.spawnEntity(ammo);

                // Hiệu ứng khói & tia lửa đầu nòng
                if (world instanceof ServerWorld serverWorld) {
                    double mx = user.getX() + look.x * 1.1;
                    double my = user.getEyeY() - 0.1 + look.y * 1.1;
                    double mz = user.getZ() + look.z * 1.1;
                    serverWorld.spawnParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE, mx, my, mz, 6, 0.08, 0.08, 0.08, 0.03);
                    serverWorld.spawnParticles(ParticleTypes.FLAME, mx, my, mz, 4, 0.05, 0.05, 0.05, 0.04);
                }

                // Âm thanh nổ súng (1.20.1 dùng trực tiếp SoundEvent, không gọi .value())
                world.playSound(null, user.getX(), user.getY(), user.getZ(),
                    SoundEvents.ENTITY_GENERIC_EXPLODE, SoundCategory.PLAYERS, 0.6f, 1.6f);

                // Trừ 1 độ bền (tự áp dụng Unbreaking)
                stack.damage(1, user, p -> p.sendToolBreakStatus(hand));

                setLoaded(stack, false);
                user.getItemCooldownManager().set(this, SHOT_COOLDOWN_TICKS);
            } else {
                // Giật nhẹ camera phía client
                user.setPitch(user.getPitch() - 2.0f);
            }
        }

        private boolean hasAmmo(PlayerEntity player) {
            return !findAmmo(player).isEmpty();
        }

        private boolean consumeOneAmmo(PlayerEntity player) {
            ItemStack ammo = findAmmo(player);
            if (ammo.isEmpty()) {
                return false;
            }
            ammo.decrement(1);
            return true;
        }

        private ItemStack findAmmo(PlayerEntity player) {
            if (player.getOffHandStack().isOf(COPPER_CARTRIDGE)) {
                return player.getOffHandStack();
            }
            for (int i = 0; i < player.getInventory().size(); i++) {
                ItemStack s = player.getInventory().getStack(i);
                if (s.isOf(COPPER_CARTRIDGE)) {
                    return s;
                }
            }
            return ItemStack.EMPTY;
        }

        @Override
        public void appendTooltip(ItemStack stack, @Nullable World world, List<Text> tooltip, TooltipContext context) {
            if (isLoaded(stack)) {
                tooltip.add(Text.literal("Trạng thái: Đã nạp đạn").formatted(Formatting.GOLD));
            } else {
                tooltip.add(Text.literal("Trạng thái: Chưa nạp đạn").formatted(Formatting.GRAY));
            }
        }
    }
}
