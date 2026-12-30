package com.example.advancedschematicannon.block;

import com.example.advancedschematicannon.AdvancedSchematicCannon;
import com.example.advancedschematicannon.ModRegistry;
import com.example.advancedschematicannon.gui.EMCSchematicCannonMenu;
import com.example.advancedschematicannon.integration.AE2Integration;
import com.example.advancedschematicannon.integration.CreateBridge;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Clearable;
import net.minecraft.world.Containers;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.energy.EnergyStorage;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;
import net.neoforged.neoforge.items.ItemStackHandler;
import org.jetbrains.annotations.Nullable;

import java.io.InputStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.ToLongFunction;

public class EMCSchematicCannonBlockEntity extends BlockEntity implements MenuProvider, Clearable {

    public static final int MAX_ENERGY = 100_000;
    public static final int FE_PER_BLOCK = 500;
    public static final int BLOCKS_PER_TICK = 256;
    private static final int MAX_AIR_VOLUME_PLACEMENTS = 50_000;

    public static final int SLOT_FUEL = 0;
    public static final int SLOT_SCHEMATIC = 1;  // 概略図モード: 概略図, フィラーモード: 範囲指定ボード
    public static final int SLOT_OUTPUT = 2;
    public static final int SLOT_FILLER_START = 3; // フィラーモード用: アイテム搬入スロット開始
    public static final int FILLER_SLOT_COLS = 4;
    // MantaUI 移行 (2026-08-02) で 13 → 16 行。制御列を 2 列詰めにしてインベントリを上げた結果、
    // 材料スロット枠の下に 3 行ぶんのクリアランスが空いたため。読み込み側は
    // 「保存済みスロット数 < TOTAL_SLOTS なら拡張して中身をコピー」で移行する (下記 loadAdditional)。
    public static final int FILLER_SLOT_ROWS = 16;
    public static final int FILLER_SLOT_COUNT = FILLER_SLOT_COLS * FILLER_SLOT_ROWS; // 64スロット
    public static final int TOTAL_SLOTS = SLOT_FILLER_START + FILLER_SLOT_COUNT; // 55

    /**
     * extractEnergy()は外部消費用(extract=0)で使えないため、内部消費メソッドを公開した
     * サブクラスで EnergyStorage.energy(protected) に直接アクセスする。
     * 旧実装のリフレクションは NeoForge アップデートでフィールド名が変わると
     * 起動不能になるため廃止。
     *
     * <p>What it receives - another mod's push through the FE capability, and the AE2 pull - marks the cannon to be
     * saved: EnergyStorage's own receive does not, and the tick marks it only while it places or its slots change, so an
     * idle cannon's FE was saved only if something else marked its chunk (measured 2026-11-06, BelugaAOS run
     * 20261106-010519-0845bc: charged to 100000 through a cable and through AE2, both read 0 after the world was reopened).
     */
    private final class InternalEnergyStorage extends EnergyStorage {
        InternalEnergyStorage(int capacity) {
            super(capacity, capacity, 0, 0);
        }
        @Override
        public int receiveEnergy(int toReceive, boolean simulate) {
            int got = super.receiveEnergy(toReceive, simulate);
            if (got > 0 && !simulate) {
                setChanged();
            }
            return got;
        }
        void consumeInternal(int amount) {
            this.energy = Math.max(0, this.energy - amount);
        }
        void setStoredInternal(int value) {
            this.energy = Math.max(0, Math.min(this.capacity, value));
        }
    }

    private final InternalEnergyStorage energyStorage = new InternalEnergyStorage(MAX_ENERGY);

    private final ItemStackHandler itemHandler = new ItemStackHandler(TOTAL_SLOTS) {
        @Override
        protected void onContentsChanged(int slot) {
            setChanged();
            if (slot == SLOT_SCHEMATIC) {
                schematicSlotChanged = true;
            }
        }

        @Override
        public boolean isItemValid(int slot, ItemStack stack) {
            if (slot == SLOT_FUEL) return supportsEmc() && hasEmcValue(stack);
            if (slot == SLOT_SCHEMATIC) {
                if (fillerMode) return isRangeBoardItem(stack);
                else return isSchematicItem(stack);
            }
            if (slot == SLOT_OUTPUT) return false;
            if (slot >= SLOT_FILLER_START && slot < SLOT_FILLER_START + FILLER_SLOT_COUNT) {
                return fillerMode; // フィラーモード時のみアイテム受け入れ
            }
            return false;
        }
    };

    /**
     * Whether this cannon supports EMC-based mechanics.
     * True only when ProjectE is installed AND this BE is attached to the EMC variant block.
     */
    public boolean supportsEmc() {
        if (!com.example.advancedschematicannon.integration.ProjectEBridge.isLoaded()) return false;
        if (!ModRegistry.PROJECTE_LOADED) return false;
        Block block = getBlockState().getBlock();
        return block instanceof EMCSchematicCannonBlock;
    }

    public enum State { IDLE, RUNNING, PAUSED, FINISHED, ERROR }

    private State state = State.IDLE;
    private UUID ownerUUID = null;

    /**
     * 公開設定。true = 誰でも開いて設定を変更できる (GUI の所有者アイコン枠が緑)、
     * false = 所有者と op だけが開ける (赤)。既定は公開 — 既存ワールドの砲は
     * この値を持たないので、読み込み時に true になり従来どおり動く。
     *
     * <p>判定の実体は {@link CannonOwnership#mayUse}（{@link #createMenu}・menu の {@code stillValid}・
     * {@code network.CannonData} の host と settings が使う）。表示だけのフラグにはしない。
     */
    private boolean publicAccess = true;

    private final List<BlockPlacement> pendingPlacements = new ArrayList<>();
    private int totalBlocks = 0;
    private int placedBlocks = 0;

    private final LinkedHashMap<String, Integer> blockSummary = new LinkedHashMap<>();
    // 撤去モード用: 範囲内の既存ブロックサマリー（loadPlacements後にblockSummaryにコピー）
    private final LinkedHashMap<String, Integer> removeSummary = new LinkedHashMap<>();

    private long cachedPlayerEmc = 0;
    private boolean ae2Available = false;

    // AE2グリッドノード（ケーブル接続用、AE2存在時のみ非null）
    private Object ae2GridNodeManager = null;

    // AE2グリッドノード初期化リトライ用カウンター（マルチプレイでのタイミング問題対策）
    private int ae2RetryCounter = 0;
    private static final int AE2_RETRY_INTERVAL = 20; // 1秒ごとにリトライ
    private static final int AE2_MAX_RETRIES = 10;    // 最大10回リトライ
    private int ae2RetryCount = 0;

    // スケマティック挿入検知
    private boolean schematicSlotChanged = false;

    // 設置中のブロック名
    private String currentBlockRegistryName = "";

    // 内部EMCバッファ（燃料スロットから変換）
    private long internalEmcBuffer = 0;

    // 不足ブロック名（設置中断時にGUIに表示）
    private String missingBlockName = "";

    // EMC使用量（現在のジョブ全体の累計）
    private long totalEmcUsed = 0;

    // 設定
    private ReplaceMode replaceMode = ReplaceMode.REPLACE_ANY;
    private boolean skipMissing = false;
    private boolean skipTileEntities = false;
    private boolean useEmc = true;
    private StorageMode storageMode = StorageMode.AE_AND_CHEST;
    private boolean reuseSchematic = false;
    private int blocksPerTick = BLOCKS_PER_TICK;

    // フィラーモード設定
    private boolean fillerMode = false;
    private FillerModule fillerModule = FillerModule.FILL;
    // Whether the pending placements hold their block entities turned, and only what comes along of them, belts as belts of
    // their own. A save from before 2026-12-25 says neither, one from before 2026-12-30 may say the first alone.
    private boolean placementsTurned = true;
    private boolean placementsJoined = true;
    // The kind of job the pending placements belong to - a filler module's (true) or a schematic's - fixed when they
    // are loaded. The replace rule reads this, not fillerMode: the mode can be switched while a job runs or is paused.
    private boolean fillerJob = false;
    // フィラーモード用: 範囲指定ボードから読み取った範囲
    private BlockPos fillerPos1 = null;
    private BlockPos fillerPos2 = null;
    // (フィラーモード用アイテムはSLOT_FILLER_START～の52スロットで管理)

    // プレビュー表示/非表示設定
    private boolean previewVisible = false;

    // クライアント同期レート制限
    private int syncCounter = 0;

    // パフォーマンス: tick毎にキャッシュされるインベントリハンドラー
    private static final Direction[] DIRECTIONS = Direction.values();
    private final List<IItemHandler> cachedInventoryHandlers = new ArrayList<>(6);


    // アニメーション用（クライアント側）
    private BlockPos currentTarget = null;
    private float prevYaw = 0, prevPitch = 40f;
    private float currentYaw = 0, currentPitch = 40f;
    private long lastAnimNano = 0;

    public enum ReplaceMode {
        DONT_REPLACE,        // 固体ブロックを置き換えない
        REPLACE_SOLID,       // 固体を固体で置き換える
        REPLACE_ANY,         // 固体を任意のブロックに置き換える
        REPLACE_EMPTY        // 固体を空気に置き換える
    }

    /** ストレージ取り出し元モード */
    public enum StorageMode {
        AE_AND_CHEST,  // AE2 + チェスト両方から取り出し
        AE_ONLY,       // AE2のみ（チェスト無視）
        CHEST_ONLY     // チェストのみ（AE2無視）
    }

    /** フィラーモジュール */
    public enum FillerModule {
        FILL,          // 埋め立て
        ERASE,         // 完全消去
        REMOVE,        // 撤去
        WALL,          // 壁作成
        TOWER,         // タワー
        BOX,           // 箱作成
        CIRCLE_WALL    // 円壁作成
    }

    public EMCSchematicCannonBlockEntity(BlockPos pos, BlockState state) {
        super(ModRegistry.EMC_CANNON_BE.get(), pos, state);
        try {
            Class.forName("appeng.api.networking.IInWorldGridNodeHost");
            ae2Available = true;
        } catch (ClassNotFoundException e) {
            ae2Available = false;
        }
    }

    /** This cannon's host on manta:data (MANTA_7_CONCEPT C4): server only, opened on load, closed with the cannon. */
    private com.manta.api.data.Host dataHost;

    @Override
    public void onLoad() {
        super.onLoad();
        // Not for an entity already removed: NeoForge runs onLoad on the next tick even for one removed since, and
        // its setRemoved has come and gone - a host opened now is never closed (the next cannon here throws opening
        // its own, second reading 13), and a grid node made now stays in the AE2 grid.
        if (isRemoved()) return;
        if (ae2Available && level != null && !level.isClientSide()) {
            tryInitAe2GridNode();
        }
        if (dataHost == null && level instanceof net.minecraft.server.level.ServerLevel serverLevel) {
            dataHost = com.example.advancedschematicannon.network.CannonData.open(this, serverLevel);
        }
    }

    /**
     * AE2グリッドノードの初期化を試みる。
     * マルチプレイではチャンクロード順やAE2初期化タイミングにより
     * onLoad()時に失敗する場合があるため、リトライ可能にする。
     */
    private void tryInitAe2GridNode() {
        if (ae2GridNodeManager != null) return; // 既に初期化済み
        try {
            var manager = new com.example.advancedschematicannon.integration.AE2GridNodeManager();
            manager.create(level, worldPosition);
            ae2GridNodeManager = manager;
            ae2RetryCount = 0;
            AdvancedSchematicCannon.LOGGER.debug("AE2 grid node created at {}", worldPosition);
        } catch (Exception | NoClassDefFoundError e) {
            // ae2Availableはfalseにしない（mod自体は存在するので、リトライで成功する可能性がある）
            AdvancedSchematicCannon.LOGGER.warn("Failed to create AE2 grid node at {} (attempt {}): {}",
                    worldPosition, ae2RetryCount + 1, e.getMessage());
        }
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        if (dataHost != null) {
            dataHost.close();
            dataHost = null;
        }
        if (ae2GridNodeManager != null) {
            try {
                ((com.example.advancedschematicannon.integration.AE2GridNodeManager) ae2GridNodeManager).destroy();
            } catch (Exception | NoClassDefFoundError e) { }
            ae2GridNodeManager = null;
        }
    }

    /**
     * Drops every slot where the cannon stands, and empties it. Both cannon blocks call this from {@code onRemove} when
     * the block is replaced by another - broken (in creative too), blown up, {@code /setblock ... destroy}, a job placing
     * over its own cannon - and not when only its facing changes. The user's decision of 2026-10-07: a broken cannon
     * spills what it holds, as a chest does; until then its slots vanished with it. Each slot is emptied through the
     * handler rather than left to {@link Containers#dropItemStack} draining the stack it is handed (IItemHandler forbids
     * changing a stack getStackInSlot returns): a job that places over its own cannon goes on to the end of that tick
     * taking material from these slots, and a slot still holding its stack would be dropped and placed both.
     */
    public void dropContents() {
        for (int i = 0; i < itemHandler.getSlots(); i++) {
            ItemStack stack = itemHandler.getStackInSlot(i);
            if (stack.isEmpty()) continue;
            itemHandler.setStackInSlot(i, ItemStack.EMPTY);
            Containers.dropItemStack(level, worldPosition.getX(), worldPosition.getY(), worldPosition.getZ(), stack);
        }
    }

    /**
     * {@link Clearable}, as for vanilla containers: {@code /setblock} and {@code /fill} without {@code destroy},
     * {@code /clone}, and a structure placing a block with block entity data here, empty the cannon before they replace
     * it, so {@link #dropContents} then finds nothing. Without it {@code /clone ... move} doubles the contents - it saves this cannon to load into the
     * target and then replaces this one, which would drop them here as well (user's decision of 2026-10-07).
     */
    @Override
    public void clearContent() {
        for (int i = 0; i < itemHandler.getSlots(); i++) {
            if (!itemHandler.getStackInSlot(i).isEmpty()) itemHandler.setStackInSlot(i, ItemStack.EMPTY);
        }
    }

    /**
     * AE2ケーブル接続用のグリッドノードホストを返す。
     * AE2が存在しない場合はnullを返す。
     */
    @Nullable
    public Object getAe2GridNodeHost() {
        return ae2GridNodeManager;
    }

    // ===== サーバーサイドtick =====
    public void serverTick() {
        if (!(level instanceof ServerLevel serverLevel)) return;

        // AE2グリッドノード初期化リトライ（マルチプレイでのタイミング問題対策）
        if (ae2Available && ae2GridNodeManager == null && ae2RetryCount < AE2_MAX_RETRIES) {
            ae2RetryCounter++;
            if (ae2RetryCounter >= AE2_RETRY_INTERVAL) {
                ae2RetryCounter = 0;
                ae2RetryCount++;
                tryInitAe2GridNode();
            }
        }

        // AE2ケーブル給電: 1tick毎に空き容量の上限まで吸い上げ
        pullEnergyFromAE2();

        if (!placementsJoined) {
            boolean turned = placementsTurned;
            placementsTurned = placementsJoined = true;
            takeOverOldJob(turned);
        }

        readChangedSlot();

        // EMC更新
        if (ownerUUID != null) {
            ServerPlayer owner = serverLevel.getServer().getPlayerList().getPlayer(ownerUUID);
            if (owner != null) {
                updateCachedEmc(owner);
            }
        }

        // 燃料アイテム消費 → 内部EMCバッファに変換
        consumeFuelItems();

        if (state != State.RUNNING) return;
        if (ownerUUID == null) return;

        ServerPlayer owner = serverLevel.getServer().getPlayerList().getPlayer(ownerUUID);
        if (owner == null) return;


        // tick開始時に隣接インベントリをキャッシュ（毎ブロック×6方向の検索を回避）
        cachedInventoryHandlers.clear();
        if (storageMode != StorageMode.AE_ONLY) {
            for (Direction dir : DIRECTIONS) {
                BlockPos neighborPos = worldPosition.relative(dir);
                IItemHandler handler = level.getCapability(
                        Capabilities.ItemHandler.BLOCK, neighborPos, dir.getOpposite());
                if (handler != null) {
                    cachedInventoryHandlers.add(handler);
                }
            }
        }

        int blocksThisTick = 0;
        Iterator<BlockPlacement> it = pendingPlacements.iterator();
        boolean emcSyncNeeded = false;

        while (it.hasNext() && blocksThisTick < blocksPerTick) {
            BlockPlacement placement = it.next();

            if (energyStorage.getEnergyStored() < FE_PER_BLOCK) {
                break;
            }

            BlockPos targetPos = placement.pos();
            BlockState originalState = placement.state();
            BlockState targetState = originalState;
            CellCost cost = costOf(placement);

            // 置換モードチェック (概略図モードだけ。フィラーモードは置換モードを使わない — CannonReplaceRule)
            BlockState existingState = serverLevel.getBlockState(targetPos);
            boolean canPlace = CannonReplaceRule.mayPlace(replaceMode, fillerJob, spot(targetState), spot(existingState));

            if (!canPlace) {
                it.remove();
                placedBlocks++;
                updateSummaryCount(originalState, cost);
                continue;
            }

            // 既存BlockEntityの保護（設置先に既にBEがある場合スキップ）
            if (skipTileEntities && existingState.hasBlockEntity()) {
                it.remove();
                placedBlocks++;
                updateSummaryCount(originalState, cost);
                continue;
            }

            // What is left out only gets room made for it. The same block there is one that has been set already.
            if (cost.kind() == CannonCost.Kind.LEFT_OUT) {
                if (existingState.isAir() || existingState.is(originalState.getBlock())) {
                    it.remove();
                    placedBlocks++;
                    continue;
                }
                targetState = Blocks.AIR.defaultBlockState();
            }

            // 素材取得: アイテム形態チェック → チェスト → AE2 → 内部EMC → プレイヤーEMC
            boolean materialsAcquired = false;
            String materialSource = "none";

            if (cost.kind() != CannonCost.Kind.OWN_ITEM) {
                long emcBefore = cachedPlayerEmc;
                NeededItem missing = pay(cost.items(), owner);
                materialsAcquired = missing == null;
                materialSource = "listed";
                emcSyncNeeded |= cachedPlayerEmc != emcBefore;
                if (!materialsAcquired) {
                    missingBlockName = missing.name(serverLevel.registryAccess());
                    // As many as the rest of the job needs: the list still has this cell's.
                    tryRequestAutoCraft(missing, Math.max(cost.items().get(missing), blockSummary.getOrDefault(missingBlockName, 0)));
                }
            } else {
                // 通常ブロック: 既存の素材取得フロー
                boolean useChest = storageMode != StorageMode.AE_ONLY;
                boolean useAe2 = ae2Available && storageMode != StorageMode.CHEST_ONLY;
                ItemStack blockItem = getItemForBlock(targetState);
                if (blockItem.isEmpty()) {
                    materialsAcquired = true;
                    materialSource = "free";
                    // free(no-item)
                } else if (fillerMode && tryExtractFromFillerSlots(targetState)) {
                    materialsAcquired = true;
                    materialSource = "filler";
                    // filler-slots
                } else if (useChest && tryExtractFromInventory(targetState)) {
                    materialsAcquired = true;
                    materialSource = "chest";
                    // chest
                } else if (useAe2 && tryExtractFromAE2(targetState)) {
                    materialsAcquired = true;
                    materialSource = "ae2";
                    AdvancedSchematicCannon.LOGGER.info(
                            "[AE2 missing craft] material acquired from AE before placement: block={} item={} pos={} pendingLeft={}",
                            BuiltInRegistries.BLOCK.getKey(targetState.getBlock()),
                            blockItem.getItem(),
                            targetPos,
                            pendingPlacements.size());
                    // ae2
                } else if (isUseEmc()) {
                    long emcCost = getEmcValue(targetState);
                    if (emcCost > 0) {
                        if (internalEmcBuffer >= emcCost) {
                            internalEmcBuffer -= emcCost;
                            totalEmcUsed += emcCost;
                            materialsAcquired = true;
                            materialSource = "internal-emc";
                            // internal-emc
                        } else if (consumeEmc(owner, emcCost)) {
                            totalEmcUsed += emcCost;
                            materialsAcquired = true;
                            materialSource = "player-emc";
                            // player-emc
                            emcSyncNeeded = true;
                        }
                    }
                }

                // 未取得かつAE2接続あり: オートクラフトを試みる（craftパターンが登録されていれば非同期で投入）
                if (!materialsAcquired && useAe2 && ae2Available) {
                    long craftAmount = countPendingCraftAmount(targetState);
                    AdvancedSchematicCannon.LOGGER.info(
                            "[AE2 missing craft] missing block detected; requesting AE craft: block={} item={} amount={} pos={} pendingLeft={} storageMode={}",
                            BuiltInRegistries.BLOCK.getKey(targetState.getBlock()),
                            blockItem.getItem(),
                            craftAmount,
                            targetPos,
                            pendingPlacements.size(),
                            storageMode);
                    tryRequestAutoCraft(targetState);
                }

                if (!materialsAcquired) {
                    missingBlockName = BuiltInRegistries.BLOCK.getKey(targetState.getBlock()).toString();
                    AdvancedSchematicCannon.LOGGER.info(
                            "[AE2 missing craft] waiting for material before placement: block={} pos={} missingBlockName={}",
                            missingBlockName,
                            targetPos,
                            missingBlockName);
                }
            }

            if (!materialsAcquired) {
                if (skipMissing) {
                    it.remove();
                    placedBlocks++;
                    updateSummaryCount(originalState, cost);
                    missingBlockName = "";
                    continue;
                }
                break;
            }
            missingBlockName = "";

            // フィラーモード撤去: 既存ブロックのアイテムをEMC変換またはストレージに搬入
            // The job's kind, not the mode switch: a removal turned to the schematic mode mid-way still collects.
            if (fillerJob && fillerModule == FillerModule.REMOVE && targetState.isAir()) {
                BlockState removedState = existingState;
                if (!removedState.isAir()) {
                    ItemStack removedItem = getItemForBlock(removedState);
                    if (!removedItem.isEmpty()) {
                        boolean handled = false;
                        // EMC変換がON: EMC値があるブロックはすべてEMCに変換
                        if (isUseEmc()) {
                            long emcValue = getEmcValue(removedState);
                            if (emcValue > 0 && com.example.advancedschematicannon.integration.ProjectEBridge.addPlayerEmc(owner, emcValue)) {
                                cachedPlayerEmc = com.example.advancedschematicannon.integration.ProjectEBridge.getPlayerEmc(owner);
                                totalEmcUsed += emcValue;
                                emcSyncNeeded = true;
                                handled = true;
                            }
                        }
                        // EMC変換されなかった場合（EMCオフ or EMC値なし）: ストレージに搬入
                        if (!handled) {
                            boolean inserted = false;
                            if (storageMode != StorageMode.AE_ONLY) {
                                inserted = tryInsertToInventory(removedItem);
                            }
                            if (!inserted && ae2Available && storageMode != StorageMode.CHEST_ONLY) {
                                inserted = tryInsertToAE2(removedItem);
                            }
                            // ストレージが満杯: 作業を停止
                            if (!inserted) {
                                state = State.PAUSED;
                                break;
                            }
                        }
                    }
                }
            }

            // The same block stands there: what is in it stays, and so does what it says of that. A cauldron with lava
            // in it is a block of its own, and still the cauldron that is to stand there.
            CompoundTag nbt = withItsHead(serverLevel, targetPos, targetState, placement.nbt());
            if (!existingState.is(targetState.getBlock()) && emptied(existingState).is(targetState.getBlock())) targetState = existingState;
            if (existingState.is(targetState.getBlock())) {
                for (Property<?> full : saysFull(targetState)) targetState = with(targetState, full, existingState);
                nbt = forStanding(serverLevel, targetPos, targetState, nbt);
            }

            // ブロック設置: NBTがある場合はネイバー更新を遅延（AE2 cable_bus等が
            // NBT復元前にネイバーチェックで自己削除されるのを防止）
            if (nbt != null && !targetState.isAir()) {
                // 1. クライアント同期もネイバー更新もなしで設置（最小限のフラグ）
                serverLevel.setBlock(targetPos, targetState, Block.UPDATE_KNOWN_SHAPE);
                // 2. NBTデータ復元（回転済みBlockStateを渡して向きNBTを補正）
                restoreBlockEntityNbt(serverLevel, targetPos, nbt, targetState);
                // 3. NBT復元後にクライアント同期+ネイバー更新（1回で済ませる）
                serverLevel.sendBlockUpdated(targetPos, targetState, targetState, Block.UPDATE_CLIENTS);
                serverLevel.updateNeighborsAt(targetPos, targetState.getBlock());
                setDown(serverLevel, targetPos, targetState);
            } else {
                serverLevel.setBlock(targetPos, targetState, Block.UPDATE_ALL);
            }
            AdvancedSchematicCannon.LOGGER.info(
                    "[AE2 missing craft] placed block: block={} pos={} source={} placed={}/{}",
                    BuiltInRegistries.BLOCK.getKey(targetState.getBlock()),
                    targetPos,
                    materialSource,
                    placedBlocks + 1,
                    totalBlocks);

            consumeEnergy(FE_PER_BLOCK);
            currentTarget = targetPos;

            placedBlocks++;
            blocksThisTick++;
            it.remove();
            updateSummaryCount(originalState, cost);
        }

        // EMC同期をtick末尾で1回だけ実行（毎ブロックsyncEmc呼出しを排除）
        if (emcSyncNeeded) {
            syncEmcToClient(owner);
        }

        // キャッシュクリア
        cachedInventoryHandlers.clear();

        if (pendingPlacements.isEmpty()) {
            state = State.FINISHED;
            currentBlockRegistryName = "";
            currentTarget = null;

            if (reuseSchematic) {
                // 再利用ON: 概略図の内容を保持、設置位置データだけクリア
                // 概略図はスキーマティックスロットに残す
            } else if (!schematicSlotChanged) {
                // 再利用OFF: 概略図を出力スロットに空で移動。設置中にスロットへ入れられた物は、この設置の概略図ではない:
                // 中身を消さずに残し、次の tick に readChangedSlot が読む
                ItemStack schematic = itemHandler.getStackInSlot(SLOT_SCHEMATIC);
                if (!schematic.isEmpty()) {
                    ItemStack emptySchematic = new ItemStack(schematic.getItem());
                    itemHandler.setStackInSlot(SLOT_OUTPUT, emptySchematic);
                    itemHandler.setStackInSlot(SLOT_SCHEMATIC, ItemStack.EMPTY);
                }
            }

            // 進捗リセット
            blockSummary.clear();
            removeSummary.clear();
            placedBlocks = 0;
            totalBlocks = 0;
            missingBlockName = "";

            AdvancedSchematicCannon.LOGGER.info("Schematic placement complete! Total EMC used: {}", totalEmcUsed);
            setChanged();
            syncToClient();
        } else if (blocksThisTick > 0) {
            setChanged();
            // レート制限: 5tickごとにクライアント同期（毎tick同期は重い）
            syncCounter++;
            if (syncCounter >= 5) {
                syncCounter = 0;
                syncToClient();
            }
        } else if (!missingBlockName.isEmpty()) {
            // 不足ブロック検出時（ブロック未設置）: クライアントに即同期
            setChanged();
            syncToClient();
        }
    }


    /** The facts of a block state {@link CannonReplaceRule} reads. */
    private static CannonReplaceRule.Spot spot(BlockState state) {
        return new CannonReplaceRule.Spot(state.isAir(), state.canBeReplaced(), !state.getFluidState().isEmpty());
    }

    /**
     * What of a cell's data the same block gets when it stands there already. The thing on a placard and the conduits of a
     * bundle are not mixed with the cell's: the same ones stay as they are, filters and all. Others go first, and fall out
     * as they do when another block takes their place. The cells of another belt are set anew: they would go on handing
     * things to that, and turning by what drove it, until the world is loaded again. What lay on it falls off.
     */
    @Nullable
    private static CompoundTag forStanding(ServerLevel serverLevel, BlockPos pos, BlockState target, @Nullable CompoundTag nbt) {
        BlockEntity be = serverLevel.getBlockEntity(pos);
        if (be == null || nbt == null) return nbt;
        if (CreateBridge.isBelt(target)) {
            CompoundTag stands = be.saveWithFullMetadata(serverLevel.registryAccess());
            BlockState was = be.getBlockState();
            boolean ofThisBelt = alikeBut(Set.of("casing", "waterlogged", "part"), was, target)
                    && stands.getInt("Length") == nbt.getInt("Length") && Objects.equals(stands.get("Controller"), nbt.get("Controller"));
            if (ofThisBelt && alikeBut(Set.of("casing", "waterlogged"), was, target)) return nbt;
            // A shaft that a player has put through the middle of a belt, or taken out, leaves it the same belt.
            if (!ofThisBelt || stands.getBoolean("IsController")) takeApart(serverLevel, pos, stands);
            anew(serverLevel, be);
            return kept("create", stands).merge(nbt);
        }
        String held = switch (BuiltInRegistries.BLOCK.getKey(be.getBlockState().getBlock()).toString()) {
            case "create:placard" -> "Item";
            case "enderio:conduit" -> "Conduits";
            default -> null;
        };
        // A placard that is empty in the schematic leaves what hangs there.
        if (held == null || !nbt.contains(held) || nbt.get(held).equals(new CompoundTag())) return nbt;
        if (nbt.get(held).equals(be.saveWithFullMetadata(serverLevel.registryAccess()).get(held))) return null;
        serverLevel.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_KNOWN_SHAPE);
        return nbt;
    }

    /**
     * What a cell of a belt is set with: the head that the schematic has for it, which has been set before it (joinBelts),
     * or itself when that is not there, for it can have been skipped, and another belt's can stand there. Create asks the head for what lies on the belt, and one
     * that is no head asks its own: two cells that name each other never end, and one whose head is missing fails.
     */
    private static CompoundTag withItsHead(ServerLevel serverLevel, BlockPos pos, BlockState target, @Nullable CompoundTag nbt) {
        if (nbt == null || !CreateBridge.isBelt(target) || nbt.getBoolean("IsController")) return nbt;
        BlockEntity head = serverLevel.getBlockEntity(NbtUtils.readBlockPos(nbt, "Controller").orElse(pos));
        if (head != null && CreateBridge.isBelt(head.getBlockState())
                && alikeBut(Set.of("casing", "waterlogged", "part"), head.getBlockState(), target)) {
            CompoundTag stands = head.saveWithFullMetadata(serverLevel.registryAccess());
            if (stands.getBoolean("IsController") && stands.getInt("Length") == nbt.getInt("Length")) return nbt;
        }
        return ofBelt(nbt, new CannonBelts.Place<>(pos, 0, 1));
    }

    /**
     * A belt that another one takes a cell of is none any more. What lies on it falls off, which its head has all of, and
     * each cell that is left is a belt of its own: it would go on handing things to a head that is another belt's, or to a
     * list that nobody moves. A belt that the cell only names stays as it is: a copy that the cannon built before
     * 2026-12-30 names the one it was copied from.
     */
    private static void takeApart(ServerLevel serverLevel, BlockPos pos, CompoundTag cell) {
        BlockPos head = NbtUtils.readBlockPos(cell, "Controller").orElse(pos);
        BlockEntity first = serverLevel.getBlockEntity(head);
        if (first == null || !CreateBridge.isBelt(first.getBlockState())) return;
        CompoundTag belt = first.saveWithFullMetadata(serverLevel.registryAccess());
        BlockPos next = CreateBridge.nextOnBelt(first.getBlockState(), head, true);
        BlockPos step = next == null ? BlockPos.ZERO : next.subtract(head);
        if (!belt.getBoolean("IsController") || belt.getInt("Length") != cell.getInt("Length")
                || !head.offset(step.multiply(cell.getInt("Index"))).equals(pos)) return;
        for (Tag lies : belt.getCompound("Inventory").getList("Items", Tag.TAG_COMPOUND)) {
            Containers.dropItemStack(serverLevel, pos.getX(), pos.getY(), pos.getZ(),
                    ItemStack.parseOptional(serverLevel.registryAccess(), ((CompoundTag) lies).getCompound("Item")));
        }
        for (int i = 0; i < belt.getInt("Length"); i++) {
            BlockPos at = head.offset(step.multiply(i));
            BlockEntity be = at.equals(pos) ? null : serverLevel.getBlockEntity(at);
            if (be == null || !CreateBridge.isBelt(be.getBlockState())) continue;
            CompoundTag stands = be.saveWithFullMetadata(serverLevel.registryAccess());
            if (!NbtUtils.writeBlockPos(head).equals(stands.get("Controller"))) continue;
            be = anew(serverLevel, be);
            if (be == null) continue;
            be.loadWithComponents(ofBelt(kept("create", stands), new CannonBelts.Place<>(at, 0, 1)), serverLevel.registryAccess());
            be.setChanged();
            serverLevel.sendBlockUpdated(at, be.getBlockState(), be.getBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    /**
     * The same block with a new block entity. It is not removed first: Create asks for the one that goes while it goes,
     * Minecraft makes another at that, and then takes the ticks away from the place, so that one would never turn.
     */
    @Nullable
    private static BlockEntity anew(ServerLevel serverLevel, BlockEntity be) {
        BlockState state = be.getBlockState();
        BlockEntity anew = state.getBlock() instanceof EntityBlock block ? block.newBlockEntity(be.getBlockPos(), state) : null;
        if (anew != null) serverLevel.setBlockEntity(anew);
        return anew;
    }

    private static boolean alikeBut(Set<String> but, BlockState state, BlockState other) {
        return state.getProperties().stream().allMatch(property ->
                but.contains(property.getName()) || state.getValue(property).equals(other.getValue(property)));
    }

    private static CompoundTag ofBelt(@Nullable CompoundTag nbt, CannonBelts.Place<BlockPos> place) {
        CompoundTag held = nbt == null ? new CompoundTag() : nbt.copy();
        held.put("Controller", NbtUtils.writeBlockPos(place.head()));
        held.putBoolean("IsController", place.index() == 0);
        held.putInt("Index", place.index());
        held.putInt("Length", place.length());
        return held;
    }

    /**
     * Gives the block entity of a cell that has been set what the cell has for it. That is only what a player has set on it
     * (emptied), so it goes on top of what the block entity holds: the same block can have stood there before, with things
     * in it.
     */
    private void restoreBlockEntityNbt(ServerLevel serverLevel, BlockPos pos, CompoundTag nbt,
                                         BlockState targetState) {
        BlockEntity be = serverLevel.getBlockEntity(pos);
        if (be == null || !holdsData(nbt)) return;

        try {
            read(be, pos, be.saveWithFullMetadata(serverLevel.registryAccess()).merge(nbt), targetState, serverLevel);
            // EnderIO gives the conduits of a bundle their nodes when the bundle is given its world, and joins them with
            // those next to it when it has been loaded. It had none of them either time: they carry nothing then, the chunk
            // is not saved any more, and breaking the bundle fails.
            if (BuiltInRegistries.BLOCK.getKey(targetState.getBlock()).toString().equals("enderio:conduit")) {
                be.setLevel(serverLevel);
                be.onLoad();
            }
            be.setChanged();
            // sendBlockUpdated は呼び出し元で実行（二重送信を回避）
        } catch (Exception e) {
            AdvancedSchematicCannon.LOGGER.debug("Failed to restore BE data at {}: {}", pos, e.getMessage());
        }
    }

    private void read(BlockEntity be, BlockPos pos, CompoundTag nbt, BlockState targetState, ServerLevel serverLevel) {
        CompoundTag restored = nbt.copy();
        // 位置情報を現在の設置先に更新
        restored.putInt("x", pos.getX());
        restored.putInt("y", pos.getY());
        restored.putInt("z", pos.getZ());

        // AE2等のmod向き補正: NBT内の向きデータを回転済みBlockStateに合わせる
        fixOrientationNbt(restored, targetState);

        // vanilla方式: loadWithComponents で完全復元
        be.loadWithComponents(restored, serverLevel.registryAccess());
    }

    /**
     * Tells a block that it has been set down, as Create's cannon tells every block; here only one that has more to do
     * then. What others do when a player places them would undo what the schematic has for them: a door sets its upper
     * half, a toolbox takes over what is in its item.
     */
    private void setDown(ServerLevel serverLevel, BlockPos pos, BlockState placed) {
        if (!CreateBridge.finishesItself(placed)) return;
        try {
            placed.getBlock().setPlacedBy(serverLevel, pos, placed, null, getItemForBlock(placed));
        } catch (Exception e) {
            AdvancedSchematicCannon.LOGGER.warn("{} at {} did not finish itself", placed, pos, e);
        }
    }

    /**
     * NBT内の向きデータを回転済みBlockStateの向きに合わせて補正する。
     * AE2のAEBaseBlockEntity は myForward/myUp を保存しており、
     * loadWithComponentsで元の向きに戻ってしまうため、ここで修正する。
     */
    private void fixOrientationNbt(CompoundTag nbt, BlockState targetState) {
        // AE2: myForward / myUp（AEBaseBlockEntity）
        if (nbt.contains("myForward")) {
            // BlockStateのfacingプロパティから正しい向きを取得
            var facingProp = targetState.getBlock().getStateDefinition().getProperty("facing");
            if (facingProp != null) {
                @SuppressWarnings("unchecked")
                var dirProp = (net.minecraft.world.level.block.state.properties.Property<Direction>) facingProp;
                Direction facing = targetState.getValue(dirProp);
                byte oldForward = nbt.getByte("myForward");
                nbt.putByte("myForward", (byte) facing.ordinal());
                if (oldForward != facing.ordinal()) {
                    AdvancedSchematicCannon.LOGGER.debug(
                            "Fixed AE2 orientation: myForward {} -> {} for {}",
                            Direction.from3DDataValue(oldForward),
                            facing,
                            BuiltInRegistries.BLOCK.getKey(targetState.getBlock()));
                }
            }
            // myUp は通常 UP のままで回転影響なし（水平回転の場合）
        }

        // vanilla DirectionalBlockEntity互換: FacingDirection
        if (nbt.contains("FacingDirection")) {
            var facingProp = targetState.getBlock().getStateDefinition().getProperty("facing");
            if (facingProp != null) {
                @SuppressWarnings("unchecked")
                var dirProp = (net.minecraft.world.level.block.state.properties.Property<Direction>) facingProp;
                Direction facing = targetState.getValue(dirProp);
                nbt.putInt("FacingDirection", facing.ordinal());
            }
        }
    }

    // クライアントサイドtick（アニメーション更新）
    public void clientTick() {
        // 砲身照準: ブロックの向きに固定
        Direction facing = getBlockState().getValue(EMCSchematicCannonBlock.FACING);
        float defaultYaw = (float) Math.toDegrees(
                Math.atan2(facing.getStepX(), facing.getStepZ()));
        updateAimAngles(defaultYaw, 40f);
    }

    private void updateSummaryCount(BlockState targetState, CellCost cost) {
        cost.items().forEach((item, n) -> blockSummary.computeIfPresent(
                item.name(level.registryAccess()), (k, v) -> v > n ? v - n : null));
        if (targetState.isAir() || cost.kind() != CannonCost.Kind.OWN_ITEM) return;
        String regName = BuiltInRegistries.BLOCK.getKey(targetState.getBlock()).toString();
        blockSummary.computeIfPresent(regName, (k, v) -> v > 1 ? v - 1 : null);
    }

    private void consumeEnergy(int amount) {
        energyStorage.consumeInternal(amount);
    }

    // ===== クライアント同期 =====
    private void syncToClient() {
        if (level instanceof ServerLevel serverLevel) {
            serverLevel.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        CompoundTag tag = new CompoundTag();
        // クライアントに必要なデータのみ送信（pendingPlacementsは巨大なため除外）
        tag.putInt("Energy", energyStorage.getEnergyStored());
        tag.putString("State", state.name());
        tag.putInt("TotalBlocks", totalBlocks);
        tag.putInt("PlacedBlocks", placedBlocks);
        tag.putLong("CachedEmc", cachedPlayerEmc);
        tag.put("Items", itemHandler.serializeNBT(registries));
        tag.putString("ReplaceMode", replaceMode.name());
        tag.putBoolean("SkipMissing", skipMissing);
        tag.putBoolean("SkipTileEntities", skipTileEntities);
        tag.putBoolean("UseEmc", useEmc);
        tag.putString("StorageMode", storageMode.name());
        tag.putBoolean("ReuseSchematic", reuseSchematic);
        tag.putInt("BlocksPerTick", blocksPerTick);
        tag.putString("CurrentBlock", currentBlockRegistryName);
        tag.putString("MissingBlock", missingBlockName);
        tag.putLong("TotalEmcUsed", totalEmcUsed);
        tag.putBoolean("PreviewVisible", previewVisible);
        // 所有者アイコン (GUI 右下) はクライアントで描くので UUID を明示的に渡す。
        // ownerUUID はサーバー側の状態なので、これが無いと SP では動いて
        // 専用サーバーでだけ顔が出ない (project CLAUDE.md §5.1)。
        // 読み側は loadAdditional の hasUUID("Owner") 分岐がそのまま使われる。
        if (ownerUUID != null) tag.putUUID("Owner", ownerUUID);
        tag.putBoolean("PublicAccess", publicAccess);
        if (currentTarget != null) {
            tag.putInt("TargetX", currentTarget.getX());
            tag.putInt("TargetY", currentTarget.getY());
            tag.putInt("TargetZ", currentTarget.getZ());
        }

        // フィラーモード
        tag.putBoolean("FillerMode", fillerMode);
        tag.putBoolean("FillerJob", fillerJob);
        tag.putString("FillerModule", fillerModule.name());
        if (fillerPos1 != null) {
            tag.putInt("FillerPos1X", fillerPos1.getX());
            tag.putInt("FillerPos1Y", fillerPos1.getY());
            tag.putInt("FillerPos1Z", fillerPos1.getZ());
        }
        if (fillerPos2 != null) {
            tag.putInt("FillerPos2X", fillerPos2.getX());
            tag.putInt("FillerPos2Y", fillerPos2.getY());
            tag.putInt("FillerPos2Z", fillerPos2.getZ());
        }

        CompoundTag summaryTag = new CompoundTag();
        for (var entry : blockSummary.entrySet()) {
            summaryTag.putInt(entry.getKey(), entry.getValue());
        }
        tag.put("BlockSummary", summaryTag);
        return tag;
    }

    @Nullable
    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    // ===== 燃料消費 =====
    /**
     * 燃料スロットのアイテムを消費し、そのEMC価値をプレイヤーのEMCに加算する。
     * ownerUUIDが設定されている場合のみ動作。
     */
    /** 燃料が入っているのに変換されない理由を出す診断の間引き用 (tick)。 */
    private int fuelDiagCooldown = 0;

    /**
     * 燃料が入っているのに変換が進まないとき、**どの条件で止まったか**を 5 秒に 1 度だけ出す。
     *
     * <p>元は全条件が黙って return するだけで、「稼働中でない」のか「所有者がオフライン」なのか
     * 「そのアイテムに EMC 価値が無い」のかが実機から区別できなかった。
     * 推測で直す前に信号を作る (project CLAUDE.md §2)。
     */
    private void reportFuelBlocked(String reason) {
        if (fuelDiagCooldown > 0) return;
        fuelDiagCooldown = 100;   // 5 秒
        AdvancedSchematicCannon.LOGGER.info(
                "[EMC fuel] {} で変換していません (pos={}, state={}, owner={})",
                reason, getBlockPos(), state, ownerUUID);
    }

    private void consumeFuelItems() {
        if (fuelDiagCooldown > 0) fuelDiagCooldown--;

        ItemStack fuelStack = itemHandler.getStackInSlot(SLOT_FUEL);
        if (fuelStack.isEmpty()) return;

        // 2026-08-02: **稼働中限定 (state == RUNNING) の条件を外した** (ユーザー承認済み)。
        //
        // 旧コメントは「idle/finished 中に消費すると、プレイヤー不在で ownerUUID が古い場合や、
        // 想定外の EMC 増加の温床になる」を理由に挙げていたが、**その「プレイヤー不在」は
        // 下の owner == null 判定が既に担保している** — 所有者がオフラインなら加算しない。
        // 稼働中限定は、UI 上は燃料スロットが常時見えているのに待機中は何も起きない、という
        // 説明のつかない挙動を生んでいた (実機で 2 度報告された)。
        // オンライン判定は残すので、旧コメントが挙げた懸念は維持されている。
        if (ownerUUID == null) {
            reportFuelBlocked("ownerUUID == null");
            return;
        }
        if (!(level instanceof ServerLevel serverLevel)) return;
        if (!com.example.advancedschematicannon.integration.ProjectEBridge.isLoaded()) {
            reportFuelBlocked("ProjectE 未ロード");
            return;
        }

        ServerPlayer owner = serverLevel.getServer().getPlayerList().getPlayer(ownerUUID);
        if (owner == null) {
            reportFuelBlocked("所有者がオフライン");
            return;
        }

        long emcValue = com.example.advancedschematicannon.integration.ProjectEBridge.getEmcValue(fuelStack);
        if (emcValue <= 0) {
            reportFuelBlocked("EMC 価値 0 (" + fuelStack.getItem() + ")");
            return;
        }

        if (!com.example.advancedschematicannon.integration.ProjectEBridge.addPlayerEmc(owner, emcValue)) {
            reportFuelBlocked("addPlayerEmc が false (ProjectE API 側)");
            return;
        }
        {
            fuelStack.shrink(1);
            if (fuelStack.isEmpty()) {
                itemHandler.setStackInSlot(SLOT_FUEL, ItemStack.EMPTY);
            }
            cachedPlayerEmc = com.example.advancedschematicannon.integration.ProjectEBridge.getPlayerEmc(owner);
            com.example.advancedschematicannon.integration.ProjectEBridge.syncPlayerEmc(owner);
            setChanged();
        }
    }

    // ===== スケマティック解析 =====

    /**
     * Reads the schematic slot after it changed. One click swaps what lies there, and the slot is never seen empty:
     * whatever lies there now, nothing read from the one before it stays. A job that runs or is paused keeps its own:
     * what was put there meanwhile is read once the job is over.
     */
    private void readChangedSlot() {
        if (!schematicSlotChanged || state == State.RUNNING || state == State.PAUSED) return;
        schematicSlotChanged = false;
        ItemStack schematicStack = itemHandler.getStackInSlot(SLOT_SCHEMATIC);
        if (isSchematicItem(schematicStack)) {
            parseAndLoadSchematic();
            return;
        }
        forgetLoaded();
        if (isRangeBoardItem(schematicStack)) {
            // 範囲指定ボード: プレビュー用に範囲を読み取り
            if (com.example.advancedschematicannon.item.RangeBoardItem.hasRange(schematicStack)) {
                fillerPos1 = com.example.advancedschematicannon.item.RangeBoardItem.getPos1(schematicStack);
                fillerPos2 = com.example.advancedschematicannon.item.RangeBoardItem.getPos2(schematicStack);
                // 撤去モード: 範囲内のブロックを即座にスキャンして材料リストに表示
                if (fillerMode && fillerModule == FillerModule.REMOVE
                        && fillerPos1 != null && fillerPos2 != null && level != null) {
                    scanRemoveRange(fillerPos1, fillerPos2);
                }
                setChanged();
                syncToClient();
            }
        }
    }

    /** Nothing read from the slot is left: the placements, the block list and its totals, the preview box. */
    private void forgetLoaded() {
        blockSummary.clear();
        removeSummary.clear();
        pendingPlacements.clear();
        totalBlocks = 0;
        placedBlocks = 0;
        currentBlockRegistryName = "";
        state = State.IDLE;
        totalEmcUsed = 0;
        missingBlockName = "";
        fillerPos1 = null;
        fillerPos2 = null;
        setChanged();
        syncToClient();
    }

    private static boolean isSchematicItem(ItemStack stack) {
        if (stack.isEmpty()) return false;
        try {
            return stack.getItem().getClass().getName()
                    .equals("com.simibubi.create.content.schematics.SchematicItem");
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isRangeBoardItem(ItemStack stack) {
        if (stack.isEmpty()) return false;
        return stack.getItem() instanceof com.example.advancedschematicannon.item.RangeBoardItem;
    }

    /** Reads the schematic in the slot. One that cannot be read leaves nothing of what was read before it. */
    private boolean parseAndLoadSchematic() {
        ItemStack schematicStack = itemHandler.getStackInSlot(SLOT_SCHEMATIC);
        // この分岐だけ無言で false を返しており、呼び出し元の
        // "Failed to parse schematic or no schematic inserted" しか残らないため、
        // 「スロットが空」なのか「概略図でない別アイテム」なのかを実機から区別できなかった。
        // 概略図スロットは範囲指定ボードも受ける都合で mayPlace フィルタが無く、
        // 任意のアイテムを入れられるので、この 2 つは実際に起こり分ける必要がある。
        if (schematicStack.isEmpty()) {
            AdvancedSchematicCannon.LOGGER.warn(
                    "[schematic] スロットが空です (pos={})", getBlockPos());
            return false;
        }
        if (!isSchematicItem(schematicStack)) {
            AdvancedSchematicCannon.LOGGER.warn(
                    "[schematic] Create の概略図ではありません: item={} class={} (pos={})",
                    net.minecraft.core.registries.BuiltInRegistries.ITEM
                            .getKey(schematicStack.getItem()),
                    schematicStack.getItem().getClass().getName(), getBlockPos());
            return false;
        }

        forgetLoaded();
        try {
            String fileName = getSchematicFileName(schematicStack);
            String ownerName = getSchematicOwner(schematicStack);
            BlockPos anchor = getSchematicAnchor(schematicStack);

            if (fileName == null || ownerName == null || anchor == null) {
                AdvancedSchematicCannon.LOGGER.warn("Schematic item missing required data components");
                return false;
            }

            if (!fileName.endsWith(".nbt")) {
                AdvancedSchematicCannon.LOGGER.warn("Invalid schematic file name: {}", fileName);
                return false;
            }

            // 概略図の回転・反転を取得
            Rotation rotation = getSchematicRotation(schematicStack);
            Mirror mirror = getSchematicMirror(schematicStack);

            Path schematicFile = findSchematicFile(ownerName, fileName);
            if (schematicFile == null || !Files.exists(schematicFile)) {
                AdvancedSchematicCannon.LOGGER.warn("Schematic file not found: {}/{}", ownerName, fileName);
                return false;
            }

            CompoundTag nbt;
            try (InputStream is = Files.newInputStream(schematicFile)) {
                nbt = NbtIo.readCompressed(is, net.minecraft.nbt.NbtAccounter.unlimitedHeap());
            }

            List<BlockPlacement> placements = parseStructureNbt(nbt, anchor, rotation, mirror);
            if (placements.isEmpty()) {
                // blocksリストが空でもsizeタグがあれば全体を空気で埋める
                // （空気のみの概略図ではblocksに空気が含まれないことがある）
                if (nbt.contains("size")) {
                    ListTag sizeTag2 = nbt.getList("size", Tag.TAG_INT);
                    long volume = (long) sizeTag2.getInt(0) * sizeTag2.getInt(1) * sizeTag2.getInt(2);
                    if (volume > MAX_AIR_VOLUME_PLACEMENTS) {
                        // 巨大ボリューム: プレースメント生成をスキップ（メモリ/NBT保護）
                        totalBlocks = (int) Math.min(volume, Integer.MAX_VALUE);
                        placedBlocks = 0;
                        state = State.IDLE;
                        pendingPlacements.clear();
                        blockSummary.clear();
                        AdvancedSchematicCannon.LOGGER.info(
                                "Air schematic volume {} exceeds limit {}, skipping placement generation",
                                volume, MAX_AIR_VOLUME_PLACEMENTS);
                        setChanged();
                        syncToClient();
                        return true;
                    }
                    placements = generateAirVolume(nbt, anchor, rotation, mirror);
                }
                if (placements.isEmpty()) {
                    AdvancedSchematicCannon.LOGGER.warn("Schematic contains no blocks");
                    return false;
                }
            }

            loadPlacements(placements, false);
            if (hasUnplacedSchematic()) dropPlacements();
            return true;

        } catch (Exception e) {
            AdvancedSchematicCannon.LOGGER.error("Failed to parse schematic", e);
            return false;
        }
    }

    /**
     * Whether the slot holds a Create schematic nobody has placed, as Create's own cannon asks it: the flag, not the
     * anchor. A new schematic carries the anchor 0, 0, 0 until it is placed; one placed at 0, 0, 0 on purpose carries
     * the same anchor and is placed. One without a file, as a finished job hands back, has nothing to place and is
     * not one. The server refuses a start on an unplaced one, the screen says why.
     */
    public boolean hasUnplacedSchematic() {
        ItemStack schematic = itemHandler.getStackInSlot(SLOT_SCHEMATIC);
        return isSchematicItem(schematic) && getSchematicFileName(schematic) != null
                && !schematic.getOrDefault(com.simibubi.create.AllDataComponents.SCHEMATIC_DEPLOYED, false);
    }

    /**
     * An unplaced schematic's placements, and the preview box round them, lie at the world's origin: neither is kept.
     * The block list and its total need no place and stay.
     */
    private void dropPlacements() {
        pendingPlacements.clear();
        fillerPos1 = null;
        fillerPos2 = null;
    }

    @Nullable
    private String getSchematicFileName(ItemStack stack) {
        try {
            var fileComponent = com.simibubi.create.AllDataComponents.SCHEMATIC_FILE;
            return stack.get(fileComponent);
        } catch (Exception | NoClassDefFoundError e) {
            return null;
        }
    }

    @Nullable
    private String getSchematicOwner(ItemStack stack) {
        try {
            var ownerComponent = com.simibubi.create.AllDataComponents.SCHEMATIC_OWNER;
            return stack.get(ownerComponent);
        } catch (Exception | NoClassDefFoundError e) {
            return null;
        }
    }

    @Nullable
    private BlockPos getSchematicAnchor(ItemStack stack) {
        try {
            var anchorComponent = com.simibubi.create.AllDataComponents.SCHEMATIC_ANCHOR;
            return stack.get(anchorComponent);
        } catch (Exception | NoClassDefFoundError e) {
            return null;
        }
    }

    private Rotation getSchematicRotation(ItemStack stack) {
        try {
            var rotComponent = com.simibubi.create.AllDataComponents.SCHEMATIC_ROTATION;
            Rotation rot = stack.get(rotComponent);
            return rot != null ? rot : Rotation.NONE;
        } catch (Exception | NoClassDefFoundError e) {
            return Rotation.NONE;
        }
    }

    private Mirror getSchematicMirror(ItemStack stack) {
        try {
            var mirrorComponent = com.simibubi.create.AllDataComponents.SCHEMATIC_MIRROR;
            Mirror mir = stack.get(mirrorComponent);
            return mir != null ? mir : Mirror.NONE;
        } catch (Exception | NoClassDefFoundError e) {
            return Mirror.NONE;
        }
    }

    @Nullable
    private Path findSchematicFile(String ownerName, String fileName) {
        if (!(level instanceof ServerLevel serverLevel)) return null;

        Path serverDir = serverLevel.getServer().getServerDirectory();
        Path uploadedDir = serverDir.resolve("schematics").resolve("uploaded");

        Path schematicPath = uploadedDir.resolve(ownerName).resolve(fileName).normalize();

        if (!schematicPath.startsWith(uploadedDir)) {
            AdvancedSchematicCannon.LOGGER.warn("Path traversal attempt blocked: {}", schematicPath);
            return null;
        }

        return schematicPath;
    }

    /**
     * NbtUtils.readBlockStateの拡張版。
     * 標準のHolderLookupで解決できないModdedブロック（AE2等）を
     * 直接レジストリ参照で解決するフォールバックを含む。
     */
    private BlockState readBlockStateSafe(CompoundTag stateTag) {
        // 1. 標準方式: NbtUtils.readBlockState
        BlockState result = NbtUtils.readBlockState(
                BuiltInRegistries.BLOCK.asLookup(), stateTag);

        if (!result.isAir() || !stateTag.contains("Name", Tag.TAG_STRING)) {
            return result;
        }

        String name = stateTag.getString("Name");
        if (name.equals("minecraft:air") || name.equals("minecraft:cave_air")
                || name.equals("minecraft:void_air") || name.isEmpty()) {
            return result;
        }

        // 2. Level経由のレジストリアクセスを試行（Modブロック解決に必要な場合あり）
        if (level != null) {
            try {
                result = NbtUtils.readBlockState(
                        level.holderLookup(Registries.BLOCK), stateTag);
                if (!result.isAir()) {
                    AdvancedSchematicCannon.LOGGER.debug("Resolved block {} via level registry", name);
                    return result;
                }
            } catch (Exception e) {
                AdvancedSchematicCannon.LOGGER.debug("Level registry lookup failed for {}: {}", name, e.getMessage());
            }
        }

        // 3. 直接レジストリ参照フォールバック（プロパティ手動解析）
        try {
            ResourceLocation blockId = ResourceLocation.parse(name);
            var blockOpt = BuiltInRegistries.BLOCK.getOptional(blockId);
            if (blockOpt.isEmpty()) {
                AdvancedSchematicCannon.LOGGER.warn("Block not found in registry: {} (mod not loaded?)", name);
                return Blocks.AIR.defaultBlockState();
            }

            Block block = blockOpt.get();
            result = block.defaultBlockState();

            // Properties適用
            if (stateTag.contains("Properties", Tag.TAG_COMPOUND)) {
                CompoundTag props = stateTag.getCompound("Properties");
                var stateDefinition = block.getStateDefinition();
                for (String propName : props.getAllKeys()) {
                    var property = stateDefinition.getProperty(propName);
                    if (property != null) {
                        result = applyBlockStateProperty(result, property, props.getString(propName));
                    }
                }
            }

            AdvancedSchematicCannon.LOGGER.info("Resolved block {} via direct registry fallback", name);
            return result;
        } catch (Exception e) {
            AdvancedSchematicCannon.LOGGER.warn("Failed to resolve block {}: {}", name, e.getMessage());
        }

        return Blocks.AIR.defaultBlockState();
    }

    @SuppressWarnings("unchecked")
    private static <T extends Comparable<T>> BlockState applyBlockStateProperty(
            BlockState state, net.minecraft.world.level.block.state.properties.Property<T> property, String value) {
        return property.getValue(value)
                .map(v -> state.setValue(property, v))
                .orElse(state);
    }

    /**
     * Block.rotate()を実装しないmodブロック向けのフォールバック回転。
     * BlockStateのfacing / horizontal_facingプロパティを手動で回転する。
     */
    @SuppressWarnings("unchecked")
    private static BlockState manualRotateFacing(BlockState state, Rotation rotation) {
        // "facing" プロパティ（全6方向）を探す
        var prop = state.getBlock().getStateDefinition().getProperty("facing");
        if (prop != null && Direction.class.isAssignableFrom(prop.getValueClass())) {
            var dirProp = (net.minecraft.world.level.block.state.properties.Property<Direction>) prop;
            Direction current = state.getValue(dirProp);
            Direction rotated = rotateFacingDirection(current, rotation);
            if (rotated != current) {
                return state.setValue(dirProp, rotated);
            }
        }
        // "horizontal_facing" プロパティを探す
        prop = state.getBlock().getStateDefinition().getProperty("horizontal_facing");
        if (prop != null && Direction.class.isAssignableFrom(prop.getValueClass())) {
            var dirProp = (net.minecraft.world.level.block.state.properties.Property<Direction>) prop;
            Direction current = state.getValue(dirProp);
            Direction rotated = rotateFacingDirection(current, rotation);
            if (rotated != current) {
                return state.setValue(dirProp, rotated);
            }
        }
        return state;
    }

    /**
     * Block.mirror()を実装しないmodブロック向けのフォールバック反転。
     */
    @SuppressWarnings("unchecked")
    private static BlockState manualMirrorFacing(BlockState state, Mirror mirror) {
        var prop = state.getBlock().getStateDefinition().getProperty("facing");
        if (prop == null) prop = state.getBlock().getStateDefinition().getProperty("horizontal_facing");
        if (prop != null && Direction.class.isAssignableFrom(prop.getValueClass())) {
            var dirProp = (net.minecraft.world.level.block.state.properties.Property<Direction>) prop;
            Direction current = state.getValue(dirProp);
            Direction mirrored = mirrorFacingDirection(current, mirror);
            if (mirrored != current) {
                return state.setValue(dirProp, mirrored);
            }
        }
        return state;
    }

    /** 水平方向を回転させる（UP/DOWNは変更しない） */
    private static Direction rotateFacingDirection(Direction dir, Rotation rotation) {
        if (dir.getAxis() == Direction.Axis.Y) return dir; // UP/DOWNは回転しない
        return switch (rotation) {
            case CLOCKWISE_90 -> dir.getClockWise();
            case CLOCKWISE_180 -> dir.getOpposite();
            case COUNTERCLOCKWISE_90 -> dir.getCounterClockWise();
            default -> dir;
        };
    }

    /**
     * NBT内の方向キーを回転/反転に合わせてリマップする。
     * AE2 cable_busのパーツ配置（ターミナル、バス等が方向キーで格納される）とファサードに対応。
     */
    private static CompoundTag rotateDirectionalNbt(CompoundTag nbt, Rotation rotation, Mirror mirror) {
        CompoundTag result = nbt.copy();
        for (Direction side : DIRECTIONS) {
            for (String key : sideKeys(side)) {
                if (nbt.contains(key, Tag.TAG_COMPOUND)) result.remove(key);
            }
        }
        for (Direction side : DIRECTIONS) {
            // mirror → rotation の順で適用
            List<String> from = sideKeys(side);
            List<String> to = sideKeys(rotateFacingDirection(mirrorFacingDirection(side, mirror), rotation));
            for (int i = 0; i < from.size(); i++) {
                if (nbt.contains(from.get(i), Tag.TAG_COMPOUND)) result.put(to.get(i), nbt.getCompound(from.get(i)).copy());
            }
        }
        return result;
    }

    /** What an AE2 cable calls a side: for the part that is on it, and for its facade. */
    private static List<String> sideKeys(Direction side) {
        String name = side.getSerializedName();
        return List.of(name, "facade" + Character.toUpperCase(name.charAt(0)) + name.substring(1));
    }

    /** 水平方向を反転させる（UP/DOWNは変更しない） */
    private static Direction mirrorFacingDirection(Direction dir, Mirror mirror) {
        return mirror.mirror(dir);
    }

    private List<BlockPlacement> parseStructureNbt(CompoundTag nbt, BlockPos anchor,
                                                      Rotation rotation, Mirror mirror) {
        List<BlockPlacement> result = new ArrayList<>();

        if (!nbt.contains("palette") || !nbt.contains("blocks")) {
            AdvancedSchematicCannon.LOGGER.warn("Invalid structure NBT: missing palette or blocks");
            return result;
        }

        ListTag paletteTag = nbt.getList("palette", Tag.TAG_COMPOUND);
        List<BlockState> palette = new ArrayList<>();

        for (int i = 0; i < paletteTag.size(); i++) {
            CompoundTag stateTag = paletteTag.getCompound(i);
            String paletteName = stateTag.contains("Name") ? stateTag.getString("Name") : "?";
            BlockState blockState = readBlockStateSafe(stateTag);
            String resolvedName = BuiltInRegistries.BLOCK.getKey(blockState.getBlock()).toString();
            if (!paletteName.equals(resolvedName) && !blockState.isAir()) {
                AdvancedSchematicCannon.LOGGER.warn("Palette[{}]: {} -> resolved as {} (mismatch!)",
                        i, paletteName, resolvedName);
            } else {
                AdvancedSchematicCannon.LOGGER.info("Palette[{}]: {} -> {} (properties: {})",
                        i, paletteName, resolvedName, blockState);
            }
            palette.add(blockState);
        }

        ListTag blocksTag = nbt.getList("blocks", Tag.TAG_COMPOUND);
        for (int i = 0; i < blocksTag.size(); i++) {
            CompoundTag blockTag = blocksTag.getCompound(i);

            ListTag posTag = blockTag.getList("pos", Tag.TAG_INT);
            int relX = posTag.getInt(0);
            int relY = posTag.getInt(1);
            int relZ = posTag.getInt(2);

            int stateIndex = blockTag.getInt("state");
            if (stateIndex < 0 || stateIndex >= palette.size()) continue;

            BlockState blockState = palette.get(stateIndex);
            // 空気ブロックも含める（REPLACE_EMPTYで既存ブロックを空気に置換する用途）

            // 反転適用（位置 + BlockState）
            // vanilla方式: pivot=原点で座標を反転
            if (mirror != Mirror.NONE) {
                if (mirror == Mirror.FRONT_BACK) relX = -relX;
                else if (mirror == Mirror.LEFT_RIGHT) relZ = -relZ;
                BlockState mirrored = blockState.mirror(mirror);
                if (mirrored == blockState) {
                    // mod側がmirror()未実装の場合、facingプロパティを手動で反転
                    blockState = manualMirrorFacing(blockState, mirror);
                } else {
                    blockState = mirrored;
                }
            }

            // 回転適用（位置 + BlockState）
            // vanilla方式: pivot=原点で座標を回転（Createのanchorが回転後のオフセットを含む）
            if (rotation != Rotation.NONE) {
                int newX = relX, newZ = relZ;
                switch (rotation) {
                    case CLOCKWISE_90 -> { newX = -relZ; newZ = relX; }
                    case CLOCKWISE_180 -> { newX = -relX; newZ = -relZ; }
                    case COUNTERCLOCKWISE_90 -> { newX = relZ; newZ = -relX; }
                    default -> {}
                }
                relX = newX;
                relZ = newZ;
                BlockState rotated = blockState.rotate(rotation);
                if (rotated == blockState) {
                    // mod側がrotate()未実装の場合、facingプロパティを手動で回転
                    blockState = manualRotateFacing(blockState, rotation);
                } else {
                    blockState = rotated;
                }
            }

            BlockPos absolutePos = anchor.offset(relX, relY, relZ);
            // BlockEntity NBTデータ。残すのは設定だけ（emptied）で、向きは減らす前に全部のデータで直す
            CompoundTag blockNbt = blockTag.contains("nbt") ? blockTag.getCompound("nbt").copy() : null;

            // AE2 cable_bus等: NBT内の方向キーを回転/反転に合わせてリマップ
            if (blockNbt != null && (rotation != Rotation.NONE || mirror != Mirror.NONE)) {
                blockNbt = rotateDirectionalNbt(blockNbt, rotation, mirror);
                blockNbt = turned(new BlockPlacement(absolutePos, blockState, blockNbt), rotation, mirror);
            }

            result.add(emptied(new BlockPlacement(absolutePos, blockState, blockNbt)));
        }
        joinBelts(result);

        AdvancedSchematicCannon.LOGGER.info("Parsed {} blocks from schematic (rotation={}, mirror={})",
                result.size(), rotation, mirror);
        return result;
    }

    /**
     * The belts of a schematic, as belts of their own ({@link CannonBelts}): the file has the head of each where it was in
     * the world then, so the copy would hand what is put on it to the belt it was copied from. The head is set first.
     */
    private static void joinBelts(List<BlockPlacement> cells) {
        Map<BlockPos, BlockState> belts = new HashMap<>();
        for (BlockPlacement cell : cells) {
            if (CreateBridge.isBelt(cell.state())) belts.put(cell.pos(), cell.state());
        }
        Map<BlockPos, CannonBelts.Place<BlockPos>> places = CannonBelts.places(belts.keySet(),
                (pos, forward) -> CreateBridge.nextOnBelt(belts.get(pos), pos, forward));
        cells.replaceAll(cell -> !places.containsKey(cell.pos()) ? cell
                : new BlockPlacement(cell.pos(), cell.state(), ofBelt(cell.nbt(), places.get(cell.pos()))));
        List<BlockPlacement> headsFirst = CannonBelts.headsFirst(cells, BlockPlacement::pos, places);
        cells.clear();
        cells.addAll(headsFirst);
    }

    /**
     * What a cell's block entity holds, turned as the cell is. The positions and directions in there only the block
     * entity knows, so it turns them itself: a copy of it that is not in the world, as in Create's cannon. One that
     * stands there already can keep what it has (a catenary mast does), and would turn again each time the schematic is
     * built over itself.
     */
    private CompoundTag turned(BlockPlacement cell, Rotation rotation, Mirror mirror) {
        if (!(level instanceof ServerLevel serverLevel) || !CreateBridge.turns(cell.state())) return cell.nbt();
        BlockEntity be = unplaced(serverLevel, cell);
        CompoundTag turned = be == null ? null : CreateBridge.turned(be, rotation, mirror);
        return turned == null ? cell.nbt() : turned;
    }

    /**
     * A cell without what is in its block, neither in the data for the block entity nor in the block state; what a player
     * has set on the block stays. Until 2026-12-25 a chest came with all that the file has in it, and nobody had paid that.
     */
    private BlockPlacement emptied(BlockPlacement cell) {
        return new BlockPlacement(cell.pos(), emptied(cell.state()), cell.nbt() == null ? null : kept(cell));
    }

    private static BlockState emptied(BlockState state) {
        for (Property<?> full : saysFull(state)) state = with(state, full, state.getBlock().defaultBlockState());
        // A cauldron with lava or snow in it is a block of its own; water costs nothing and stays.
        if (state.is(Blocks.LAVA_CAULDRON) || state.is(Blocks.POWDER_SNOW_CAULDRON)) return Blocks.CAULDRON.defaultBlockState();
        return CreateBridge.emptied(state);
    }

    /**
     * By what a block says that there is something in it, whichever mod it is of. A jukebox that says it has a record takes
     * no other and gives none back; a lectern and its book, a shelf alike; a furnace without fuel would burn for ever; for
     * the honey in a hive and the bone meal in a composter there is no other word; an energy cell would look charged.
     */
    private static List<Property<?>> saysFull(BlockState state) {
        return state.getProperties().stream().filter(property -> switch (property.getName()) {
            case "has_record", "has_book", "honey_level", "fullness" -> true;
            case "lit" -> state.getBlock() instanceof AbstractFurnaceBlock;
            case "level" -> state.hasBlockEntity() || state.is(Blocks.COMPOSTER);
            default -> property.getName().matches("has_bottle_\\d|slot_\\d_occupied");
        }).toList();
    }

    private static <T extends Comparable<T>> BlockState with(BlockState state, Property<T> property, BlockState as) {
        return state.setValue(property, as.getValue(property));
    }

    /** Out of what a cell's block entity holds, what {@link CannonKeeps} names and what Create's cannon would set. */
    private CompoundTag kept(BlockPlacement cell) {
        CompoundTag kept = kept(BuiltInRegistries.BLOCK.getKey(cell.state().getBlock()).getNamespace(), cell.nbt());
        BlockEntity be = level instanceof ServerLevel serverLevel ? unplaced(serverLevel, cell) : null;
        CompoundTag safe = be == null ? null : CreateBridge.safeData(be);
        return safe == null ? kept : kept.merge(safe);
    }

    private static CompoundTag kept(String mod, CompoundTag held) {
        CompoundTag kept = new CompoundTag();
        for (String key : held.getAllKeys()) {
            Tag value = held.get(key);
            switch (CannonKeeps.keeps(mod, key)) {
                case YES -> kept.put(key, value);
                case UNLESS_ITEM -> {
                    if (!holdsItem(value)) kept.put(key, value);
                }
                case PARTS -> kept.put(key, keptOfParts(mod, value));
                case NO -> {
                }
            }
        }
        return kept;
    }

    private static Tag keptOfParts(String mod, Tag parts) {
        if (parts instanceof CompoundTag part) return kept(mod, part);
        if (!(parts instanceof ListTag list)) return parts;
        ListTag kept = new ListTag();
        for (Tag part : list) kept.add(keptOfParts(mod, part));
        return kept;
    }

    /** Whether there is something in it that has an item's id. */
    private static boolean holdsItem(Tag value) {
        if (value instanceof ListTag list) return list.stream().anyMatch(EMCSchematicCannonBlockEntity::holdsItem);
        if (!(value instanceof CompoundTag held)) return false;
        ResourceLocation id = ResourceLocation.tryParse(held.getString("id"));
        return id != null && BuiltInRegistries.ITEM.containsKey(id)
                || held.getAllKeys().stream().anyMatch(key -> holdsItem(held.get(key)));
    }

    /**
     * A job that an older version has saved: its belts name those they were copied from; before that its cells held all that
     * the schematic has for them, and at first not turned.
     */
    private void takeOverOldJob(boolean turned) {
        if (fillerJob || pendingPlacements.isEmpty()) return;
        ItemStack schematic = itemHandler.getStackInSlot(SLOT_SCHEMATIC);
        Rotation rotation = getSchematicRotation(schematic);
        Mirror mirror = getSchematicMirror(schematic);
        List<BlockPlacement> cells = new ArrayList<>(pendingPlacements);
        if (!turned && (rotation != Rotation.NONE || mirror != Mirror.NONE)) {
            cells.replaceAll(p -> p.nbt() == null ? p : new BlockPlacement(p.pos(), p.state(), turned(p, rotation, mirror)));
        }
        cells.replaceAll(this::emptied);
        joinBelts(cells);
        queue(cells);
        setChanged();
        syncToClient();
    }

    /**
     * sizeタグから概略図ボリューム全体の空気プレースメントを生成する。
     * 空気のみの概略図でblocksリストが空の場合に使用。
     */
    private List<BlockPlacement> generateAirVolume(CompoundTag nbt, BlockPos anchor,
                                                     Rotation rotation, Mirror mirror) {
        List<BlockPlacement> result = new ArrayList<>();
        ListTag sizeTag = nbt.getList("size", Tag.TAG_INT);
        if (sizeTag.size() < 3) return result;

        int sizeX = sizeTag.getInt(0);
        int sizeY = sizeTag.getInt(1);
        int sizeZ = sizeTag.getInt(2);
        BlockState air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();

        for (int y = 0; y < sizeY; y++) {
            for (int z = 0; z < sizeZ; z++) {
                for (int x = 0; x < sizeX; x++) {
                    int relX = x, relZ = z;

                    if (mirror != Mirror.NONE) {
                        if (mirror == Mirror.FRONT_BACK) relX = -relX;
                        else if (mirror == Mirror.LEFT_RIGHT) relZ = -relZ;
                    }
                    if (rotation != Rotation.NONE) {
                        int newX = relX, newZ = relZ;
                        switch (rotation) {
                            case CLOCKWISE_90 -> { newX = -relZ; newZ = relX; }
                            case CLOCKWISE_180 -> { newX = -relX; newZ = -relZ; }
                            case COUNTERCLOCKWISE_90 -> { newX = relZ; newZ = -relX; }
                            default -> {}
                        }
                        relX = newX;
                        relZ = newZ;
                    }

                    result.add(new BlockPlacement(anchor.offset(relX, y, relZ), air));
                }
            }
        }

        AdvancedSchematicCannon.LOGGER.info("Generated {} air placements from schematic size {}x{}x{}",
                result.size(), sizeX, sizeY, sizeZ);
        return result;
    }

    /**
     * What a block is put together from, by the names of the items (NeededItem.named): the cable, the parts and the facades
     * of an AE2 cable, the conduits of an EnderIO bundle. Null for any other block.
     */
    @Nullable
    private List<String> partsOf(BlockPlacement cell) {
        CompoundTag held = cell.nbt() == null ? new CompoundTag() : cell.nbt();
        List<String> parts = new ArrayList<>();
        switch (BuiltInRegistries.BLOCK.getKey(cell.state().getBlock()).toString()) {
            case "ae2:cable_bus" -> {
                if (held.contains("cable", Tag.TAG_COMPOUND)) parts.add(held.getCompound("cable").getString("id"));
                for (Direction side : DIRECTIONS) {
                    List<String> keys = sideKeys(side);
                    if (held.contains(keys.get(0), Tag.TAG_COMPOUND)) parts.add(held.getCompound(keys.get(0)).getString("id"));
                    if (held.contains(keys.get(1), Tag.TAG_COMPOUND)) {
                        ItemStack of = getItemForBlock(readBlockStateSafe(held.getCompound(keys.get(1))));
                        if (!of.isEmpty()) parts.add(madeOf("ae2:facade", "ae2:facade_item", BuiltInRegistries.ITEM.getKey(of.getItem()).toString()));
                    }
                }
            }
            case "enderio:conduit" -> {
                for (Tag conduit : held.getList("Conduits", Tag.TAG_STRING)) parts.add(madeOf("enderio:conduit", "enderio:conduit", conduit.getAsString()));
            }
            default -> {
                return null;
            }
        }
        return parts;
    }

    private static String madeOf(String item, String component, String what) {
        return item + "[" + component + "=" + StringTag.valueOf(what) + "]";
    }

    // ===== EMC操作 (ProjectE optional — ProjectEBridge guards class loading) =====
    private long getEmcValue(BlockState blockState) {
        if (!com.example.advancedschematicannon.integration.ProjectEBridge.isLoaded()) return 0;
        ItemStack stack = new ItemStack(blockState.getBlock().asItem());
        return com.example.advancedschematicannon.integration.ProjectEBridge.getEmcValue(stack);
    }

    private long getEmcValue(ItemStack stack) {
        return com.example.advancedschematicannon.integration.ProjectEBridge.getEmcValue(stack);
    }

    private static boolean hasEmcValue(ItemStack stack) {
        return com.example.advancedschematicannon.integration.ProjectEBridge.hasEmcValue(stack);
    }

    /**
     * EMCを消費する（クライアント同期なし・バッチ用）。
     * syncEmcToClient()をtick末尾で1回だけ呼ぶこと。
     */
    private boolean consumeEmc(ServerPlayer player, long amount) {
        boolean ok = com.example.advancedschematicannon.integration.ProjectEBridge.consumePlayerEmc(player, amount);
        if (ok) {
            cachedPlayerEmc = com.example.advancedschematicannon.integration.ProjectEBridge.getPlayerEmc(player);
        }
        return ok;
    }

    /** tick末尾でEMC同期を1回だけ実行（バッチ） */
    private void syncEmcToClient(ServerPlayer player) {
        com.example.advancedschematicannon.integration.ProjectEBridge.syncPlayerEmc(player);
    }

    private void updateCachedEmc(ServerPlayer player) {
        cachedPlayerEmc = com.example.advancedschematicannon.integration.ProjectEBridge.getPlayerEmc(player);
    }

    // ===== What a cell costs (CannonCost) =====

    /** What a cell costs, and for all but {@link CannonCost.Kind#OWN_ITEM} how many of what. */
    private record CellCost(CannonCost.Kind kind, Map<NeededItem, Integer> items) {
        private static final CellCost OWN_ITEM = new CellCost(CannonCost.Kind.OWN_ITEM, Map.of());
    }

    // The cell that was asked for last. One that waits for its material is asked for again every tick, and what breaking
    // it gives can be a matter of luck: it must not get cheaper by waiting.
    private BlockPlacement pricedCell;
    private CellCost pricedCost;

    private CellCost costOf(BlockPlacement cell) {
        if (cell != pricedCell) {
            pricedCost = price(cell);
            pricedCell = cell;
        }
        return pricedCost;
    }

    private CellCost price(BlockPlacement cell) {
        BlockState target = cell.state();
        // A filler sets what it takes as blocks.
        if (fillerJob || target.isAir() || !(level instanceof ServerLevel serverLevel)) return CellCost.OWN_ITEM;
        List<String> parts = partsOf(cell);
        if (parts != null) {
            Map<NeededItem, Integer> each = new LinkedHashMap<>();
            for (String part : parts) {
                NeededItem item = NeededItem.named(part, serverLevel.registryAccess());
                if (item != null) each.merge(item, 1, Integer::sum);
                // AE2 passes over a part that it does not know. EnderIO then gives none of the conduits a node, and a chunk
                // with such a bundle in it is not saved.
                else if (part.startsWith("enderio:")) return new CellCost(CannonCost.Kind.LEFT_OUT, Map.of());
            }
            // With nothing on it there is no such block.
            return new CellCost(each.isEmpty() ? CannonCost.Kind.LEFT_OUT : CannonCost.Kind.LISTED, each);
        }
        BlockEntity be = unplaced(serverLevel, cell);
        CreateBridge.Cost cost = CreateBridge.cost(target, be);
        if (cost == null) return CellCost.OWN_ITEM;
        ItemStack own = getItemForBlock(target);
        Map<NeededItem, Integer> drops = cost.items() == null && own.isEmpty() ? drops(serverLevel, cell, be) : Map.of();
        boolean part = be != null && drops.isEmpty() && holdsData(cell.nbt()) && CreateBridge.isPart(be);
        CannonCost.Kind kind = CannonCost.kind(cost.items() != null, cost.refused(), !own.isEmpty(), part);
        Map<NeededItem, Integer> items = switch (kind) {
            case LISTED -> cost.items();
            case DROPS -> drops;
            case OWN_ITEM, LEFT_OUT -> Map.of();
        };
        return items.equals(Map.of(NeededItem.any(own.getItem()), 1)) ? CellCost.OWN_ITEM : new CellCost(kind, items);
    }

    /** The block entity that a cell will get, not in the world: what the cell costs can depend on what it holds. */
    @Nullable
    private BlockEntity unplaced(ServerLevel serverLevel, BlockPlacement cell) {
        if (!(cell.state().getBlock() instanceof EntityBlock block)) return null;
        // One of EnderIO's would join the networks or areas of the world for good, and has nothing to tell Create.
        if (BuiltInRegistries.BLOCK.getKey(cell.state().getBlock()).getNamespace().equals("enderio")) return null;
        try {
            BlockEntity be = block.newBlockEntity(cell.pos(), cell.state());
            if (be == null) return null;
            if (cell.nbt() != null) read(be, cell.pos(), cell.nbt(), cell.state(), serverLevel);
            be.setLevel(serverLevel);
            return be;
        } catch (Exception e) {
            AdvancedSchematicCannon.LOGGER.debug("No block entity to price {} with: {}", cell.state(), e.getMessage());
            return null;
        }
    }

    /** Whether a schematic holds more for a block entity than that there is one. */
    private static boolean holdsData(@Nullable CompoundTag nbt) {
        return nbt != null && !Set.of("id", "x", "y", "z").containsAll(nbt.getAllKeys());
    }

    /** What breaking a cell by hand gives. */
    private static Map<NeededItem, Integer> drops(ServerLevel serverLevel, BlockPlacement cell, @Nullable BlockEntity be) {
        Map<NeededItem, Integer> items = new LinkedHashMap<>();
        try {
            for (ItemStack stack : Block.getDrops(cell.state(), serverLevel, cell.pos(), be)) {
                if (!stack.isEmpty()) items.merge(NeededItem.any(stack.getItem()), stack.getCount(), Integer::sum);
            }
        } catch (Exception e) {
            AdvancedSchematicCannon.LOGGER.debug("What {} drops is not known: {}", cell.state(), e.getMessage());
        }
        return items;
    }

    /**
     * Takes all that a cell costs, or nothing, and then returns the first item there is not enough of. A cell that waits
     * asks every tick, so what the places say they have is only counted at first. Two of them can mean the same items
     * (AE2 reads the chest beside the cannon through a storage bus): when it is taken, each is asked for what has not
     * come yet, and all of it goes back when that is not enough.
     */
    @Nullable
    private NeededItem pay(Map<NeededItem, Integer> cost, ServerPlayer owner) {
        // EMC buys a plain item, not one that is made of something in particular.
        ToLongFunction<NeededItem> emcEach = item -> isUseEmc() && (item.made() == null || item.made().isEmpty()) ? getEmcValue(item.stack(1)) : 0L;
        long emcThere = Math.max(internalEmcBuffer, cachedPlayerEmc);
        CannonCost.Rest<NeededItem> rest = CannonCost.take(cost, (item, count) -> takeFromInventory(item, count, null),
                (item, count) -> takeFromAE2(item, count, null), emcEach, emcThere);
        if (rest.missing() != null) return rest.missing();
        List<ItemStack> taken = new ArrayList<>();
        rest = CannonCost.take(cost, (item, count) -> takeFromInventory(item, count, taken),
                (item, count) -> takeFromAE2(item, count, taken), emcEach, emcThere);
        if (rest.missing() != null) {
            giveBack(taken);
            return rest.missing();
        }
        if (rest.emc() > 0) {
            if (internalEmcBuffer >= rest.emc()) {
                internalEmcBuffer -= rest.emc();
            } else if (!consumeEmc(owner, rest.emc())) {
                giveBack(taken);
                return cost.keySet().iterator().next();
            }
            totalEmcUsed += rest.emc();
        }
        return null;
    }

    /** Takes so many of an item out of the chests into {@code taken}, or with null only counts; returns how many. */
    private int takeFromInventory(NeededItem item, int count, @Nullable List<ItemStack> taken) {
        int got = 0;
        for (IItemHandler handler : cachedInventoryHandlers) {
            for (int slot = 0; slot < handler.getSlots() && got < count; slot++) {
                ItemStack there = handler.getStackInSlot(slot);
                if (!item.is(there) || handler.extractItem(slot, 1, true).isEmpty()) continue;
                if (taken == null) {
                    got += Math.min(count - got, there.getCount());
                    continue;
                }
                // A slot can hold more than it gives at once (a drawer).
                ItemStack out;
                while (got < count && !(out = handler.extractItem(slot, count - got, false)).isEmpty()) {
                    got += out.getCount();
                    taken.add(out);
                }
            }
        }
        return got;
    }

    /** The same out of AE2. */
    private int takeFromAE2(NeededItem item, int count, @Nullable List<ItemStack> taken) {
        if (count == 0 || !ae2Available || storageMode == StorageMode.CHEST_ONLY) return 0;
        int got = AE2Integration.extractItems(ae2GridNodeManager, item.stack(1), count, taken == null, level, worldPosition);
        if (got > 0 && taken != null) taken.add(item.stack(got));
        return got;
    }

    private void giveBack(List<ItemStack> taken) {
        for (ItemStack stack : taken) {
            for (IItemHandler handler : cachedInventoryHandlers) stack = ItemHandlerHelper.insertItem(handler, stack, false);
            // One at a time: of a whole stack AE2 is also said to have taken it when only a part has fitted.
            while (!stack.isEmpty() && tryInsertToAE2(stack.copyWithCount(1))) stack.shrink(1);
            if (!stack.isEmpty()) {
                Containers.dropItemStack(level, worldPosition.getX(), worldPosition.getY(), worldPosition.getZ(), stack);
            }
        }
    }

    // ===== 隣接チェスト連携 =====

    /**
     * ブロックに対応するアイテムを取得する。
     * Block.asItem()に加え、レジストリ名の一致も試す。
     */
    private ItemStack getItemForBlock(BlockState targetState) {
        Block block = targetState.getBlock();

        // 1. Block.asItem() で直接取得
        net.minecraft.world.item.Item item = block.asItem();
        if (item != net.minecraft.world.item.Items.AIR) {
            return new ItemStack(item);
        }

        // 2. レジストリ名が同じアイテムを検索（Mod製ブロックの一部はasItem()が正しく返さない）
        ResourceLocation blockId = BuiltInRegistries.BLOCK.getKey(block);
        if (BuiltInRegistries.ITEM.containsKey(blockId)) {
            item = BuiltInRegistries.ITEM.get(blockId);
            if (item != net.minecraft.world.item.Items.AIR) {
                return new ItemStack(item);
            }
        }

        return ItemStack.EMPTY;
    }

    private boolean tryExtractFromInventory(BlockState targetState) {
        Block targetBlock = targetState.getBlock();
        ItemStack needed = getItemForBlock(targetState);
        if (needed.isEmpty()) return false;

        for (IItemHandler handler : cachedInventoryHandlers) {
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                ItemStack inSlot = handler.getStackInSlot(slot);
                if (inSlot.isEmpty()) continue;

                boolean matches = ItemStack.isSameItem(inSlot, needed);
                if (!matches && inSlot.getItem() instanceof net.minecraft.world.item.BlockItem blockItem) {
                    matches = blockItem.getBlock() == targetBlock;
                }

                if (matches) {
                    ItemStack extracted = handler.extractItem(slot, 1, false);
                    if (!extracted.isEmpty()) return true;
                }
            }
        }
        return false;
    }

    // ===== AE2連携 =====
    private boolean tryExtractFromAE2(BlockState blockState) {
        if (!ae2Available) return false;
        try {
            // 自身のグリッドノード → 隣接AE2グリッドのフォールバック付き
            return AE2Integration.tryExtractItem(ae2GridNodeManager, blockState, level, worldPosition);
        } catch (Exception e) {
            AdvancedSchematicCannon.LOGGER.warn("AE2 extraction exception: {}", e.getMessage());
            return false;
        }
    }

    // ===== フィラースロットからの素材取得 =====

    /** フィラーアイテムスロットから一致するブロックアイテムを1個消費する */
    private boolean tryExtractFromFillerSlots(BlockState targetState) {
        var targetBlock = targetState.getBlock();
        net.minecraft.world.item.Item targetItem = targetBlock.asItem();
        if (targetItem == net.minecraft.world.item.Items.AIR) {
            var blockId = BuiltInRegistries.BLOCK.getKey(targetBlock);
            if (BuiltInRegistries.ITEM.containsKey(blockId)) {
                targetItem = BuiltInRegistries.ITEM.get(blockId);
            }
        }
        if (targetItem == net.minecraft.world.item.Items.AIR) return false;

        for (int i = SLOT_FILLER_START; i < SLOT_FILLER_START + FILLER_SLOT_COUNT; i++) {
            ItemStack stack = itemHandler.getStackInSlot(i);
            if (stack.isEmpty()) continue;
            boolean matches = stack.getItem() == targetItem;
            if (!matches && stack.getItem() instanceof net.minecraft.world.item.BlockItem blockItem) {
                matches = blockItem.getBlock() == targetBlock;
            }
            if (matches) {
                itemHandler.extractItem(i, 1, false);
                return true;
            }
        }
        return false;
    }

    // ===== 撤去モジュール用: アイテム搬入 =====

    /** 隣接チェストにアイテムを搬入する */
    private boolean tryInsertToInventory(ItemStack stack) {
        if (stack.isEmpty()) return false;
        for (IItemHandler handler : cachedInventoryHandlers) {
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                ItemStack remainder = handler.insertItem(slot, stack.copy(), false);
                if (remainder.isEmpty()) return true;
            }
        }
        return false;
    }

    /** AE2 MEネットワークにアイテムを搬入する */
    private boolean tryInsertToAE2(ItemStack stack) {
        if (!ae2Available || stack.isEmpty()) return false;
        try {
            return AE2Integration.tryInsertItem(ae2GridNodeManager, stack, level, worldPosition);
        } catch (Exception | NoClassDefFoundError e) {
            return false;
        }
    }

    /** AE2にcraft patternが登録されていれば自動クラフトを要求する */
    private void tryRequestAutoCraft(BlockState blockState) {
        if (!ae2Available) {
            AdvancedSchematicCannon.LOGGER.debug("[AE2 autocraft] skipped: ae2Available=false");
            return;
        }
        if (ae2GridNodeManager == null) {
            AdvancedSchematicCannon.LOGGER.debug("[AE2 autocraft] skipped: ae2GridNodeManager=null");
        }
        try {
            long craftAmount = countPendingCraftAmount(blockState);
            boolean submitted = AE2Integration.tryAutoCraft(
                    ae2GridNodeManager, blockState, level, worldPosition, craftAmount);
            AdvancedSchematicCannon.LOGGER.debug("[AE2 autocraft] tryAutoCraft({} x{}) -> {}",
                    blockState.getBlock(), craftAmount, submitted);
        } catch (Exception | NoClassDefFoundError e) {
            AdvancedSchematicCannon.LOGGER.warn("[AE2 autocraft] tryRequestAutoCraft exception", e);
        }
    }

    /** The same for one of the items of a cell that costs several. */
    private void tryRequestAutoCraft(NeededItem item, long amount) {
        if (!ae2Available || storageMode == StorageMode.CHEST_ONLY) return;
        AE2Integration.tryAutoCraft(ae2GridNodeManager, item.stack(1), level, worldPosition, amount);
    }

    private long countPendingCraftAmount(BlockState blockState) {
        ItemStack targetItem = getItemForBlock(blockState);
        if (targetItem.isEmpty()) return 1L;

        long amount = 0L;
        for (BlockPlacement placement : pendingPlacements) {
            ItemStack placementItem = getItemForBlock(placement.state());
            if (!placementItem.isEmpty() && placementItem.getItem() == targetItem.getItem()) {
                amount += placementItem.getCount();
            }
        }
        return Math.max(1L, amount);
    }

    /** AE2グリッドから FE を取り出して内部バッファを満たす（1tickあたり最大 receivable エネルギー） */
    private void pullEnergyFromAE2() {
        if (!ae2Available || ae2GridNodeManager == null) return;
        int space = MAX_ENERGY - energyStorage.getEnergyStored();
        if (space <= 0) return;
        int maxPerTick = Math.min(space, 10_000); // 最大 10k FE/tick
        try {
            int received = AE2Integration.transferEnergyFromAE2(ae2GridNodeManager, maxPerTick);
            if (received > 0) {
                energyStorage.receiveEnergy(received, false);
            }
        } catch (Exception | NoClassDefFoundError e) {
            // ignored
        }
    }

    // ===== 操作 =====
    public void startPlacement(ServerPlayer player) {
        if (state == State.RUNNING || state == State.PAUSED) return;
        // A swap and the start can both arrive before the next tick has read the slot.
        readChangedSlot();

        if (fillerMode) {
            if (pendingPlacements.isEmpty()) {
                if (!generateFillerPlacements(player)) {
                    AdvancedSchematicCannon.LOGGER.warn("Failed to generate filler placements");
                    state = State.ERROR;
                    setChanged();
                    syncToClient();
                    return;
                }
            }
        } else {
            if (hasUnplacedSchematic()) {
                AdvancedSchematicCannon.LOGGER.warn("Start refused: the schematic is not placed (pos={})", getBlockPos());
                state = State.ERROR;
                setChanged();
                syncToClient();
                return;
            }
            if (pendingPlacements.isEmpty()) {
                if (!parseAndLoadSchematic()) {
                    AdvancedSchematicCannon.LOGGER.warn("Failed to parse schematic or no schematic inserted");
                    state = State.ERROR;
                    setChanged();
                    syncToClient();
                    return;
                }
            }
        }

        // Starting does not change the owner (CannonOwnership.used) - only a cannon nobody owns goes to the starter.
        // The job runs on the owner: their EMC, and only while they are online.
        this.ownerUUID = CannonOwnership.used(ownerUUID, player.getUUID());
        this.state = State.RUNNING;
        this.placedBlocks = 0;
        setChanged();
        syncToClient();
    }


    public void pausePlacement() {
        if (state == State.RUNNING) {
            state = State.PAUSED;
            setChanged();
            syncToClient();
        }
    }

    public void resumePlacement() {
        if (state == State.PAUSED) {
            state = State.RUNNING;
            setChanged();
            syncToClient();
        }
    }

    public void stopPlacement() {
        state = State.IDLE;
        pendingPlacements.clear();
        blockSummary.clear();
        removeSummary.clear();
        placedBlocks = 0;
        totalBlocks = 0;
        missingBlockName = "";
        totalEmcUsed = 0;
        currentTarget = null;
        fillerPos1 = null;
        fillerPos2 = null;
        setChanged();
        syncToClient();
    }

    // ===== The wiki's stand-in (改善1, 2026-10-07) =====

    /** A loaded schematic's blocks for the wiki's stand-in: registry name, count. */
    private static final String[][] WIKI_BLOCKS = {
            {"minecraft:stone_bricks", "512"}, {"minecraft:oak_planks", "384"}, {"minecraft:spruce_log", "96"},
            {"minecraft:glass_pane", "160"}, {"minecraft:bricks", "224"}, {"minecraft:oak_stairs", "128"},
            {"minecraft:stone_brick_slab", "64"}, {"minecraft:lantern", "24"}, {"minecraft:oak_door", "8"},
            {"minecraft:white_wool", "48"}, {"minecraft:cobblestone", "256"}, {"minecraft:oak_fence", "72"}};

    /**
     * Makes this block entity - one the wiki's stand-in built, in no level, so its writes and its sync reach nothing
     * ({@code EMCSchematicCannonScreenV2.wikiCreate}) - a cannon with a schematic loaded: the block list and its total,
     * three quarters of its energy, {@code owner} as its owner, the AE2 storage choices offered so the storage selector
     * can be shown turning, and a speed of 3 blocks a tick - the default 256 would place the whole list at once.
     */
    public void wikiDemo(UUID owner) {
        ownerUUID = owner;
        ae2Available = true;
        blocksPerTick = 3;
        energyStorage.setStoredInternal(MAX_ENERGY * 3 / 4);
        wikiLoad();
    }

    /** The schematic read again, as a start after a stop reads it: the block list, the total, nothing placed. */
    private void wikiLoad() {
        blockSummary.clear();
        int total = 0;
        for (String[] block : WIKI_BLOCKS) {
            int count = Integer.parseInt(block[1]);
            blockSummary.put(block[0], count);
            total += count;
        }
        totalBlocks = total;
        placedBlocks = 0;
    }

    /**
     * The block list of BelugaAOS's UI sweep's "block-list-long" state (AscScreenCatalogue): the first {@code count}
     * blocks of the registry that have an item, so the list holds more than it shows and its scrollbar thumb is up to be
     * dragged. Called on the catalogue's cannon - a block entity of this client only - and, like the stand-in's, it places,
     * writes and sends nothing.
     */
    public void sweepLongList(int count) {
        blockSummary.clear();
        for (Block block : BuiltInRegistries.BLOCK) {
            if (blockSummary.size() >= count) break;
            if (block.asItem() != net.minecraft.world.item.Items.AIR) {
                blockSummary.put(BuiltInRegistries.BLOCK.getKey(block).toString(), 64);
            }
        }
        totalBlocks = 64 * blockSummary.size();
        placedBlocks = 0;
    }

    /** The blocks a range holds for the stand-in's removal: registry name, count. */
    private static final String[][] WIKI_RANGE = {
            {"minecraft:dirt", "288"}, {"minecraft:stone", "160"}, {"minecraft:grass_block", "96"},
            {"minecraft:oak_log", "24"}, {"minecraft:oak_leaves", "64"}, {"minecraft:gravel", "32"}};
    /** The blocks a range takes for the stand-in's other filler modules. */
    private static final int WIKI_FILLER_TOTAL = 480;

    /**
     * The range read as {@link #generateFillerPlacements} reads it at a filler start: the removal lists the blocks the
     * range holds; the other modules have a total and no list.
     */
    private void wikiLoadRange() {
        blockSummary.clear();
        int total = 0;
        if (fillerModule == FillerModule.REMOVE) {
            for (String[] block : WIKI_RANGE) {
                int count = Integer.parseInt(block[1]);
                blockSummary.put(block[0], count);
                total += count;
            }
        } else {
            total = WIKI_FILLER_TOTAL;
        }
        totalBlocks = total;
        placedBlocks = 0;
    }

    /**
     * The stand-in's play, pause and stop, as {@code network.CannonData}'s action applies them to a real cannon - without
     * a player, a level or placements: a start reads the schematic again after a stop, and in the filler mode reads the
     * range - an error without a range board holding a range in the schematic slot, as {@link #startPlacement} answers
     * through {@link #generateFillerPlacements}.
     */
    public void wikiAction(String action) {
        switch (action) {
            case "START" -> {
                if (state == State.RUNNING || state == State.PAUSED) return;
                if (fillerMode) {
                    ItemStack board = itemHandler.getStackInSlot(SLOT_SCHEMATIC);
                    if (!isRangeBoardItem(board)
                            || !com.example.advancedschematicannon.item.RangeBoardItem.hasRange(board)) {
                        state = State.ERROR;
                        return;
                    }
                    wikiLoadRange();
                } else if (totalBlocks <= 0) {
                    wikiLoad();
                }
                placedBlocks = 0;
                state = State.RUNNING;
            }
            case "PAUSE" -> pausePlacement();
            case "RESUME" -> resumePlacement();
            case "STOP" -> stopPlacement();
            default -> { }
        }
    }

    /**
     * The stand-in at work: {@code blocks} more placed while running; at the total it finishes as the cannon's tick
     * finishes - the list and the progress reset.
     */
    public void wikiPlace(int blocks) {
        if (state != State.RUNNING || blocks <= 0) return;
        placedBlocks = Math.min(totalBlocks, placedBlocks + blocks);
        if (placedBlocks >= totalBlocks) {
            state = State.FINISHED;
            blockSummary.clear();
            placedBlocks = 0;
            totalBlocks = 0;
        }
    }

    // ===== フィラーモード: プレースメント生成 =====

    private boolean generateFillerPlacements(ServerPlayer player) {
        ItemStack rangeBoardStack = itemHandler.getStackInSlot(SLOT_SCHEMATIC);
        if (!isRangeBoardItem(rangeBoardStack)) {
            AdvancedSchematicCannon.LOGGER.warn("Filler mode requires a Range Board in the schematic slot");
            return false;
        }

        if (!com.example.advancedschematicannon.item.RangeBoardItem.hasRange(rangeBoardStack)) {
            AdvancedSchematicCannon.LOGGER.warn("Range Board has no range set");
            return false;
        }

        fillerPos1 = com.example.advancedschematicannon.item.RangeBoardItem.getPos1(rangeBoardStack);
        fillerPos2 = com.example.advancedschematicannon.item.RangeBoardItem.getPos2(rangeBoardStack);

        if (fillerPos1 == null || fillerPos2 == null) return false;

        BlockPos min = new BlockPos(
                Math.min(fillerPos1.getX(), fillerPos2.getX()),
                Math.min(fillerPos1.getY(), fillerPos2.getY()),
                Math.min(fillerPos1.getZ(), fillerPos2.getZ()));
        BlockPos max = new BlockPos(
                Math.max(fillerPos1.getX(), fillerPos2.getX()),
                Math.max(fillerPos1.getY(), fillerPos2.getY()),
                Math.max(fillerPos1.getZ(), fillerPos2.getZ()));

        // フィラーアイテムスロットからブロック状態を取得（最初の非空スロットを使用）
        BlockState fillState = Blocks.AIR.defaultBlockState();
        for (int i = SLOT_FILLER_START; i < SLOT_FILLER_START + FILLER_SLOT_COUNT; i++) {
            ItemStack fillerItem = itemHandler.getStackInSlot(i);
            if (!fillerItem.isEmpty()) {
                var blockOpt = BuiltInRegistries.BLOCK.getOptional(
                        BuiltInRegistries.ITEM.getKey(fillerItem.getItem()));
                if (blockOpt.isPresent() && blockOpt.get() != Blocks.AIR) {
                    fillState = blockOpt.get().defaultBlockState();
                    break;
                } else if (fillerItem.getItem() instanceof net.minecraft.world.item.BlockItem blockItem) {
                    fillState = blockItem.getBlock().defaultBlockState();
                    break;
                }
            }
        }

        List<BlockPlacement> placements = switch (fillerModule) {
            case FILL -> generateFillPlacements(min, max, fillState);
            case ERASE -> generateErasePlacements(min, max);
            case REMOVE -> generateRemovePlacements(min, max);
            case WALL -> generateWallPlacements(min, max, fillState);
            case TOWER -> generateTowerPlacements(min, max, fillState);
            case BOX -> generateBoxPlacements(min, max, fillState);
            case CIRCLE_WALL -> generateCircleWallPlacements(min, max, fillState);
        };

        if (placements.isEmpty()) return false;

        loadPlacements(placements, true);
        // 撤去モード: removeSummaryをblockSummaryにコピー
        if (fillerModule == FillerModule.REMOVE && !removeSummary.isEmpty()) {
            blockSummary.clear();
            blockSummary.putAll(removeSummary);
        }
        return true;
    }

    /** 埋め立てモジュール: 範囲内をブロックで埋める。モブがいる場合は消去。 */
    private List<BlockPlacement> generateFillPlacements(BlockPos min, BlockPos max, BlockState fillState) {
        List<BlockPlacement> placements = new ArrayList<>();
        if (fillState.isAir()) return placements;

        // 範囲内のモブを消去
        if (level instanceof ServerLevel serverLevel) {
            net.minecraft.world.phys.AABB area = new net.minecraft.world.phys.AABB(
                    min.getX(), min.getY(), min.getZ(),
                    max.getX() + 1, max.getY() + 1, max.getZ() + 1);
            var entities = serverLevel.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, area);
            for (var mob : entities) {
                mob.discard();
            }
        }

        for (int y = min.getY(); y <= max.getY(); y++) {
            for (int z = min.getZ(); z <= max.getZ(); z++) {
                for (int x = min.getX(); x <= max.getX(); x++) {
                    placements.add(new BlockPlacement(new BlockPos(x, y, z), fillState));
                }
            }
        }
        return placements;
    }

    /** 完全消去モジュール: 範囲内のブロックを消去（アイテムドロップなし） */
    private List<BlockPlacement> generateErasePlacements(BlockPos min, BlockPos max) {
        List<BlockPlacement> placements = new ArrayList<>();
        // 上から下へ消去（空気ブロックはスキップ）
        for (int y = max.getY(); y >= min.getY(); y--) {
            for (int z = min.getZ(); z <= max.getZ(); z++) {
                for (int x = min.getX(); x <= max.getX(); x++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!level.getBlockState(pos).isAir()) {
                        placements.add(new BlockPlacement(pos, Blocks.AIR.defaultBlockState()));
                    }
                }
            }
        }
        return placements;
    }

    /** 撤去モジュール: 上から下に撤去（アイテムはAE/チェストに搬入可能） */
    private List<BlockPlacement> generateRemovePlacements(BlockPos min, BlockPos max) {
        List<BlockPlacement> placements = new ArrayList<>();
        // 撤去対象のブロックをサマリー用に記録
        removeSummary.clear();
        for (int y = max.getY(); y >= min.getY(); y--) {
            for (int z = min.getZ(); z <= max.getZ(); z++) {
                for (int x = min.getX(); x <= max.getX(); x++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    BlockState existing = level.getBlockState(pos);
                    if (!existing.isAir()) {
                        placements.add(new BlockPlacement(pos, Blocks.AIR.defaultBlockState()));
                        String regName = BuiltInRegistries.BLOCK.getKey(existing.getBlock()).toString();
                        removeSummary.merge(regName, 1, Integer::sum);
                    }
                }
            }
        }
        return placements;
    }

    /** 撤去モード: 範囲内のブロックをスキャンしてサマリーのみ構築（配置リストは作らない） */
    private void scanRemoveRange(BlockPos p1, BlockPos p2) {
        if (level == null) return;
        BlockPos min = new BlockPos(
                Math.min(p1.getX(), p2.getX()),
                Math.min(p1.getY(), p2.getY()),
                Math.min(p1.getZ(), p2.getZ()));
        BlockPos max = new BlockPos(
                Math.max(p1.getX(), p2.getX()),
                Math.max(p1.getY(), p2.getY()),
                Math.max(p1.getZ(), p2.getZ()));
        // 巨大範囲によるサーバtick内スパイクを防ぐため、体積上限を設ける。
        long volume = (long)(max.getX() - min.getX() + 1)
                    * (long)(max.getY() - min.getY() + 1)
                    * (long)(max.getZ() - min.getZ() + 1);
        if (volume > MAX_AIR_VOLUME_PLACEMENTS) {
            AdvancedSchematicCannon.LOGGER.warn(
                    "scanRemoveRange aborted: volume {} exceeds limit {} (set smaller range)",
                    volume, MAX_AIR_VOLUME_PLACEMENTS);
            removeSummary.clear();
            blockSummary.clear();
            totalBlocks = 0;
            placedBlocks = 0;
            state = State.ERROR;
            return;
        }
        removeSummary.clear();
        for (int y = max.getY(); y >= min.getY(); y--) {
            for (int z = min.getZ(); z <= max.getZ(); z++) {
                for (int x = min.getX(); x <= max.getX(); x++) {
                    BlockState existing = level.getBlockState(new BlockPos(x, y, z));
                    if (!existing.isAir()) {
                        String regName = BuiltInRegistries.BLOCK.getKey(existing.getBlock()).toString();
                        removeSummary.merge(regName, 1, Integer::sum);
                    }
                }
            }
        }
        blockSummary.clear();
        blockSummary.putAll(removeSummary);
        totalBlocks = removeSummary.values().stream().mapToInt(Integer::intValue).sum();
        placedBlocks = 0;
    }

    /** 壁作成モジュール: 範囲の外周に沿って壁を作成 */
    private List<BlockPlacement> generateWallPlacements(BlockPos min, BlockPos max, BlockState fillState) {
        List<BlockPlacement> placements = new ArrayList<>();
        if (fillState.isAir()) return placements;

        for (int y = min.getY(); y <= max.getY(); y++) {
            for (int z = min.getZ(); z <= max.getZ(); z++) {
                for (int x = min.getX(); x <= max.getX(); x++) {
                    // 外周のみ配置（4面の壁）
                    if (x == min.getX() || x == max.getX() || z == min.getZ() || z == max.getZ()) {
                        placements.add(new BlockPlacement(new BlockPos(x, y, z), fillState));
                    }
                }
            }
        }
        return placements;
    }

    /** タワーモジュール: 最下段に既存ブロックがある位置のみ上へ積み上げる */
    private List<BlockPlacement> generateTowerPlacements(BlockPos min, BlockPos max, BlockState fillState) {
        List<BlockPlacement> placements = new ArrayList<>();
        if (!(level instanceof ServerLevel serverLevel)) return placements;

        for (int z = min.getZ(); z <= max.getZ(); z++) {
            for (int x = min.getX(); x <= max.getX(); x++) {
                // 最下段のブロックを基準にする（空気の場合はスキップ）
                BlockState baseState = serverLevel.getBlockState(new BlockPos(x, min.getY(), z));
                if (baseState.isAir()) continue;

                // 積み上げるブロック: フィラーアイテムが指定されていればそれ、なければ基底ブロック
                BlockState towerState = fillState.isAir() ? baseState : fillState;

                for (int y = min.getY() + 1; y <= max.getY(); y++) {
                    placements.add(new BlockPlacement(new BlockPos(x, y, z), towerState));
                }
            }
        }
        return placements;
    }

    /** 箱作成モジュール: 中が空洞の箱を作成 */
    private List<BlockPlacement> generateBoxPlacements(BlockPos min, BlockPos max, BlockState fillState) {
        List<BlockPlacement> placements = new ArrayList<>();
        if (fillState.isAir()) return placements;

        for (int y = min.getY(); y <= max.getY(); y++) {
            for (int z = min.getZ(); z <= max.getZ(); z++) {
                for (int x = min.getX(); x <= max.getX(); x++) {
                    // 6面のいずれかに接していれば外殻
                    boolean isShell = x == min.getX() || x == max.getX()
                            || y == min.getY() || y == max.getY()
                            || z == min.getZ() || z == max.getZ();
                    if (isShell) {
                        placements.add(new BlockPlacement(new BlockPos(x, y, z), fillState));
                    }
                }
            }
        }
        return placements;
    }

    /** 円壁作成モジュール: 範囲内に円筒形の壁を作成 */
    private List<BlockPlacement> generateCircleWallPlacements(BlockPos min, BlockPos max, BlockState fillState) {
        List<BlockPlacement> placements = new ArrayList<>();
        if (fillState.isAir()) return placements;

        double centerX = (min.getX() + max.getX()) / 2.0;
        double centerZ = (min.getZ() + max.getZ()) / 2.0;
        double radiusX = (max.getX() - min.getX()) / 2.0;
        double radiusZ = (max.getZ() - min.getZ()) / 2.0;

        if (radiusX < 0.5 || radiusZ < 0.5) return placements;

        for (int y = min.getY(); y <= max.getY(); y++) {
            // Y層ごとにリセット
            java.util.Set<Long> placed = new java.util.HashSet<>();

            // X軸スキャン: 各Xに対して楕円上のZ座標を計算（上下2点）
            for (int x = min.getX(); x <= max.getX(); x++) {
                double dx = (x + 0.5 - centerX) / radiusX;
                if (dx * dx > 1.0) continue;
                double zOffset = radiusZ * Math.sqrt(1.0 - dx * dx);

                int zTop = (int) Math.floor(centerZ + zOffset);
                int zBot = (int) Math.floor(centerZ - zOffset);

                for (int bz : new int[]{zTop, zBot}) {
                    if (bz < min.getZ() || bz > max.getZ()) continue;
                    long key = ((long) x << 32) | (bz & 0xFFFFFFFFL);
                    if (placed.add(key)) {
                        placements.add(new BlockPlacement(new BlockPos(x, y, bz), fillState));
                    }
                }
            }

            // Z軸スキャン: 各Zに対して楕円上のX座標を計算（左右2点）
            for (int z = min.getZ(); z <= max.getZ(); z++) {
                double dz = (z + 0.5 - centerZ) / radiusZ;
                if (dz * dz > 1.0) continue;
                double xOffset = radiusX * Math.sqrt(1.0 - dz * dz);

                int xRight = (int) Math.floor(centerX + xOffset);
                int xLeft = (int) Math.floor(centerX - xOffset);

                for (int bx : new int[]{xRight, xLeft}) {
                    if (bx < min.getX() || bx > max.getX()) continue;
                    long key = ((long) bx << 32) | (z & 0xFFFFFFFFL);
                    if (placed.add(key)) {
                        placements.add(new BlockPlacement(new BlockPos(bx, y, z), fillState));
                    }
                }
            }
        }
        return placements;
    }

    /** Loads a job's placements; {@code fillerJob} says whether a filler module generated them (else a schematic). */
    public void loadPlacements(List<BlockPlacement> placements, boolean fillerJob) {
        this.fillerJob = fillerJob;
        // Turned and emptied as they were read: a first tick that comes after this has nothing to take over.
        placementsTurned = placementsJoined = true;
        totalBlocks = placements.size();
        placedBlocks = 0;
        state = State.IDLE;
        missingBlockName = "";
        totalEmcUsed = 0;

        // プレビュー用バウンディングボックスを計算（フィラーモードでは既にfillerPos1/2が設定済み）
        if (!fillerMode && !placements.isEmpty()) {
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (BlockPlacement p : placements) {
                BlockPos pos = p.pos();
                minX = Math.min(minX, pos.getX()); minY = Math.min(minY, pos.getY()); minZ = Math.min(minZ, pos.getZ());
                maxX = Math.max(maxX, pos.getX()); maxY = Math.max(maxY, pos.getY()); maxZ = Math.max(maxZ, pos.getZ());
            }
            fillerPos1 = new BlockPos(minX, minY, minZ);
            fillerPos2 = new BlockPos(maxX, maxY, maxZ);
        }

        queue(placements);

        setChanged();
        syncToClient();
    }

    /** Takes in the cells that are still to be set, and lists what they cost. */
    private void queue(List<BlockPlacement> placements) {
        pendingPlacements.clear();
        blockSummary.clear();
        List<BlockPlacement> rest = new ArrayList<>();
        for (BlockPlacement p : placements) {
            CellCost cost = costOf(p);
            // Room for what is left out comes first: what it belongs to needs it as soon as it has been set (setDown).
            (cost.kind() == CannonCost.Kind.LEFT_OUT ? pendingPlacements : rest).add(p);
            cost.items().forEach((item, n) -> blockSummary.merge(item.name(level.registryAccess()), n, Integer::sum));
            if (cost.kind() != CannonCost.Kind.OWN_ITEM) continue;
            if (p.state().isAir()) continue; // 空気はサマリーに含めない
            String regName = BuiltInRegistries.BLOCK.getKey(p.state().getBlock()).toString();
            blockSummary.merge(regName, 1, Integer::sum);
        }
        pendingPlacements.addAll(rest);
    }

    // ===== 設定 =====
    public ReplaceMode getReplaceMode() { return replaceMode; }
    public boolean isSkipMissing() { return skipMissing; }
    public boolean isSkipTileEntities() { return skipTileEntities; }
    public boolean isUseEmc() { return supportsEmc() && useEmc; }
    public int getBlocksPerTick() { return blocksPerTick; }

    public void setReplaceMode(ReplaceMode mode) { this.replaceMode = mode; setChanged(); }
    public void setSkipMissing(boolean skip) { this.skipMissing = skip; setChanged(); }
    public void setSkipTileEntities(boolean skip) { this.skipTileEntities = skip; setChanged(); }
    public void setUseEmc(boolean use) { if (!supportsEmc()) { this.useEmc = false; return; } this.useEmc = use; setChanged(); }
    public StorageMode getStorageMode() { return storageMode; }
    public void setStorageMode(StorageMode mode) { this.storageMode = mode; setChanged(); }
    public boolean isReuseSchematic() { return reuseSchematic; }
    public void setReuseSchematic(boolean reuse) { this.reuseSchematic = reuse; setChanged(); }
    public void setBlocksPerTick(int speed) { this.blocksPerTick = Math.max(1, Math.min(BLOCKS_PER_TICK, speed)); setChanged(); }

    // フィラーモード設定
    public boolean isFillerMode() { return fillerMode; }
    public void setFillerMode(boolean filler) {
        this.fillerMode = filler;
        // モード切替時にスロット内の互換性のないアイテムを排出
        ItemStack schematicStack = itemHandler.getStackInSlot(SLOT_SCHEMATIC);
        if (!schematicStack.isEmpty()) {
            boolean incompatible = filler ? isSchematicItem(schematicStack) : isRangeBoardItem(schematicStack);
            if (incompatible) {
                itemHandler.setStackInSlot(SLOT_SCHEMATIC, ItemStack.EMPTY);
                if (level != null && !level.isClientSide) {
                    net.minecraft.world.entity.item.ItemEntity itemEntity =
                            new net.minecraft.world.entity.item.ItemEntity(level,
                                    worldPosition.getX() + 0.5, worldPosition.getY() + 1.0, worldPosition.getZ() + 0.5,
                                    schematicStack);
                    level.addFreshEntity(itemEntity);
                }
            }
        }
        setChanged();
    }
    public FillerModule getFillerModule() { return fillerModule; }
    public void setFillerModule(FillerModule module) { this.fillerModule = module; setChanged(); }
    public BlockPos getFillerPos1() { return fillerPos1; }
    public BlockPos getFillerPos2() { return fillerPos2; }
    public boolean isPreviewVisible() { return previewVisible; }
    public void setPreviewVisible(boolean visible) { this.previewVisible = visible; setChanged(); }
    /** フィラースロットから最初の非空アイテムを取得（表示用） */
    public ItemStack getFirstFillerItem() {
        for (int i = SLOT_FILLER_START; i < SLOT_FILLER_START + FILLER_SLOT_COUNT; i++) {
            ItemStack stack = itemHandler.getStackInSlot(i);
            if (!stack.isEmpty()) return stack;
        }
        return ItemStack.EMPTY;
    }

    // ===== アニメーション =====
    public BlockPos getCurrentTarget() { return currentTarget; }
    public float getAnimYaw(float partialTick) { return prevYaw + (currentYaw - prevYaw) * partialTick; }
    public float getAnimPitch(float partialTick) { return prevPitch + (currentPitch - prevPitch) * partialTick; }

    /** デルタタイム基準のなめらかな補間で砲身角度を更新 */
    public void updateAimAngles(float targetYaw, float targetPitch) {
        long now = System.nanoTime();
        float dt = (now - lastAnimNano) / 1_000_000_000f;
        lastAnimNano = now;
        dt = Math.min(dt, 0.1f); // 初回や極端なラグを制限

        prevYaw = currentYaw;
        prevPitch = currentPitch;

        // 指数減衰補間: speed値が大きいほど速く追従
        float speed = 6.0f;
        float factor = 1.0f - (float) Math.exp(-speed * dt);

        float yawDiff = targetYaw - currentYaw;
        while (yawDiff > 180) yawDiff -= 360;
        while (yawDiff < -180) yawDiff += 360;
        currentYaw += yawDiff * factor;
        currentPitch += (targetPitch - currentPitch) * factor;
    }

    // ===== ゲッター =====
    public EnergyStorage getEnergyStorage() { return energyStorage; }
    public ItemStackHandler getItemHandler() { return itemHandler; }
    public State getCannonState() { return state; }
    public int getTotalBlocks() { return totalBlocks; }
    public int getPlacedBlocks() { return placedBlocks; }
    public long getCachedPlayerEmc() { return cachedPlayerEmc; }
    public List<BlockPlacement> getPendingPlacements() { return Collections.unmodifiableList(pendingPlacements); }
    public LinkedHashMap<String, Integer> getBlockSummary() { return blockSummary; }
    public UUID getOwnerUUID() { return ownerUUID; }
    public boolean isPublicAccess() { return publicAccess; }
    public void setPublicAccess(boolean v) { this.publicAccess = v; setChanged(); syncToClient(); }
    public boolean isAe2Available() { return ae2Available; }
    public String getCurrentBlockRegistryName() { return currentBlockRegistryName; }
    public long getInternalEmcBuffer() { return internalEmcBuffer; }
    public String getMissingBlockName() { return missingBlockName; }
    public long getTotalEmcUsed() { return totalEmcUsed; }

    // ===== 所有者 (判定は CannonOwnership) =====

    /**
     * Records the player who placed this cannon as its owner, from both blocks' {@code setPlacedBy}. A fake player -
     * Create's deployer places blocks as one - is nobody's hand, so its cannon stays unowned until a player opens it
     * or starts a job on it.
     */
    public void placedBy(@Nullable LivingEntity placer) {
        UUID player = placer instanceof ServerPlayer p && !(p instanceof FakePlayer) ? p.getUUID() : null;
        ownerUUID = CannonOwnership.placed(ownerUUID, player);
        setChanged();
        syncToClient();
    }

    /** {@link CannonOwnership#actsAsOwner}: the owner, an op, or anyone while nobody owns this cannon. */
    public boolean actsAsOwner(Player player) {
        return CannonOwnership.actsAsOwner(ownerUUID, player.getUUID(), player.hasPermissions(2));
    }

    /** {@link CannonOwnership#mayUse}: open the screen and change the settings. */
    public boolean mayUse(Player player) {
        return CannonOwnership.mayUse(ownerUUID, player.getUUID(), player.hasPermissions(2), publicAccess);
    }

    /**
     * Tells a refused player why on the action bar; {@code key} takes the owner's name as its one argument. The name
     * comes from the server's profile cache, which every login enters; the UUID stands in if it is not there.
     */
    public void refuse(ServerPlayer player, String key) {
        String owner = Optional.ofNullable(player.server.getProfileCache()).flatMap(cache -> cache.get(ownerUUID))
                .map(profile -> profile.getName()).orElse(String.valueOf(ownerUUID));
        player.displayClientMessage(Component.translatable(key, owner), true);
    }

    // ===== セーブ/ロード =====
    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putInt("Energy", energyStorage.getEnergyStored());
        tag.putString("State", state.name());
        tag.putInt("TotalBlocks", totalBlocks);
        tag.putInt("PlacedBlocks", placedBlocks);
        tag.putLong("CachedEmc", cachedPlayerEmc);
        if (ownerUUID != null) tag.putUUID("Owner", ownerUUID);
        tag.putBoolean("PublicAccess", publicAccess);

        tag.put("Items", itemHandler.serializeNBT(registries));
        tag.putBoolean("SlotRead", !schematicSlotChanged);

        tag.putString("ReplaceMode", replaceMode.name());
        tag.putBoolean("SkipMissing", skipMissing);
        tag.putBoolean("SkipTileEntities", skipTileEntities);
        tag.putBoolean("UseEmc", useEmc);
        tag.putString("StorageMode", storageMode.name());
        tag.putBoolean("ReuseSchematic", reuseSchematic);
        tag.putInt("BlocksPerTick", blocksPerTick);
        tag.putString("CurrentBlock", currentBlockRegistryName);
        tag.putLong("InternalEmc", internalEmcBuffer);
        tag.putString("MissingBlock", missingBlockName);
        tag.putLong("TotalEmcUsed", totalEmcUsed);
        tag.putBoolean("PreviewVisible", previewVisible);
        if (currentTarget != null) {
            tag.putInt("TargetX", currentTarget.getX());
            tag.putInt("TargetY", currentTarget.getY());
            tag.putInt("TargetZ", currentTarget.getZ());
        }

        // フィラーモード
        tag.putBoolean("FillerMode", fillerMode);
        tag.putBoolean("FillerJob", fillerJob);
        tag.putString("FillerModule", fillerModule.name());
        if (fillerPos1 != null) {
            tag.putInt("FillerPos1X", fillerPos1.getX());
            tag.putInt("FillerPos1Y", fillerPos1.getY());
            tag.putInt("FillerPos1Z", fillerPos1.getZ());
        }
        if (fillerPos2 != null) {
            tag.putInt("FillerPos2X", fillerPos2.getX());
            tag.putInt("FillerPos2Y", fillerPos2.getY());
            tag.putInt("FillerPos2Z", fillerPos2.getZ());
        }

        CompoundTag summaryTag = new CompoundTag();
        for (var entry : blockSummary.entrySet()) {
            summaryTag.putInt(entry.getKey(), entry.getValue());
        }
        tag.put("BlockSummary", summaryTag);

        // プレースメント保存
        ListTag placementList = new ListTag();
        for (BlockPlacement p : pendingPlacements) {
            CompoundTag pt = new CompoundTag();
            pt.putInt("X", p.pos().getX());
            pt.putInt("Y", p.pos().getY());
            pt.putInt("Z", p.pos().getZ());
            pt.put("BlockState", NbtUtils.writeBlockState(p.state()));
            if (p.nbt() != null) {
                pt.put("TileNbt", p.nbt());
            }
            placementList.add(pt);
        }
        tag.put("Placements", placementList);
        tag.putBoolean("PlacementsTurned", placementsTurned);
        tag.putBoolean("PlacementsJoined", placementsJoined);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);

        if (tag.contains("Energy")) {
            try {
                var field = EnergyStorage.class.getDeclaredField("energy");
                field.setAccessible(true);
                field.setInt(energyStorage, Math.min(tag.getInt("Energy"), MAX_ENERGY));
            } catch (Exception e) {
                energyStorage.receiveEnergy(tag.getInt("Energy"), false);
            }
        }
        if (tag.contains("State")) {
            try { state = State.valueOf(tag.getString("State")); }
            catch (Exception e) { state = State.IDLE; }
        }
        totalBlocks = tag.getInt("TotalBlocks");
        placedBlocks = tag.getInt("PlacedBlocks");
        cachedPlayerEmc = tag.getLong("CachedEmc");
        if (tag.hasUUID("Owner")) ownerUUID = tag.getUUID("Owner");
        // 旧セーブには無いので、既定 true (= 公開) のままにする。
        if (tag.contains("PublicAccess")) publicAccess = tag.getBoolean("PublicAccess");

        if (tag.contains("Items")) {
            itemHandler.deserializeNBT(registries, tag.getCompound("Items"));
            // 旧バージョン(4スロット)からの移行: スロット数が足りない場合は再作成
            if (itemHandler.getSlots() < TOTAL_SLOTS) {
                ItemStackHandler oldHandler = new ItemStackHandler(itemHandler.getSlots());
                oldHandler.deserializeNBT(registries, tag.getCompound("Items"));
                // サイズを強制的に拡張するため、新しいハンドラーで再初期化
                itemHandler.setSize(TOTAL_SLOTS);
                for (int i = 0; i < oldHandler.getSlots(); i++) {
                    itemHandler.setStackInSlot(i, oldHandler.getStackInSlot(i));
                }
            }
        }

        if (tag.contains("ReplaceMode")) {
            String modeName = tag.getString("ReplaceMode");
            replaceMode = switch (modeName) {
                case "AIR_ONLY" -> ReplaceMode.REPLACE_EMPTY;
                case "ANY" -> ReplaceMode.REPLACE_ANY;
                case "SOLID_ONLY" -> ReplaceMode.REPLACE_SOLID;
                default -> {
                    try { yield ReplaceMode.valueOf(modeName); }
                    catch (Exception e) { yield ReplaceMode.REPLACE_ANY; }
                }
            };
        }
        skipMissing = tag.getBoolean("SkipMissing");
        skipTileEntities = tag.getBoolean("SkipTileEntities");
        if (tag.contains("UseEmc")) useEmc = tag.getBoolean("UseEmc");
        if (tag.contains("StorageMode")) {
            try { storageMode = StorageMode.valueOf(tag.getString("StorageMode")); }
            catch (Exception e) { storageMode = StorageMode.AE_AND_CHEST; }
        }
        if (tag.contains("ReuseSchematic")) reuseSchematic = tag.getBoolean("ReuseSchematic");
        if (tag.contains("BlocksPerTick")) blocksPerTick = tag.getInt("BlocksPerTick");
        if (tag.contains("CurrentBlock")) currentBlockRegistryName = tag.getString("CurrentBlock");
        if (tag.contains("InternalEmc")) internalEmcBuffer = tag.getLong("InternalEmc");
        if (tag.contains("MissingBlock")) missingBlockName = tag.getString("MissingBlock");
        if (tag.contains("TotalEmcUsed")) totalEmcUsed = tag.getLong("TotalEmcUsed");

        // プレビュー表示設定
        if (tag.contains("PreviewVisible")) previewVisible = tag.getBoolean("PreviewVisible");

        // 照準ターゲット
        if (tag.contains("TargetX")) {
            currentTarget = new BlockPos(tag.getInt("TargetX"), tag.getInt("TargetY"), tag.getInt("TargetZ"));
        } else {
            currentTarget = null;
        }

        // フィラーモード
        if (tag.contains("FillerMode")) fillerMode = tag.getBoolean("FillerMode");
        // A save from before FillerJob existed: the job is the kind of the mode it was saved in.
        fillerJob = tag.contains("FillerJob") ? tag.getBoolean("FillerJob") : fillerMode;
        if (tag.contains("FillerModule")) {
            try { fillerModule = FillerModule.valueOf(tag.getString("FillerModule")); }
            catch (Exception e) { fillerModule = FillerModule.FILL; }
        }
        if (tag.contains("FillerPos1X")) {
            fillerPos1 = new BlockPos(tag.getInt("FillerPos1X"), tag.getInt("FillerPos1Y"), tag.getInt("FillerPos1Z"));
        } else { fillerPos1 = null; }
        if (tag.contains("FillerPos2X")) {
            fillerPos2 = new BlockPos(tag.getInt("FillerPos2X"), tag.getInt("FillerPos2Y"), tag.getInt("FillerPos2Z"));
        } else { fillerPos2 = null; }

        blockSummary.clear();
        if (tag.contains("BlockSummary")) {
            CompoundTag summaryTag = tag.getCompound("BlockSummary");
            for (String key : summaryTag.getAllKeys()) {
                blockSummary.put(key, summaryTag.getInt(key));
            }
        }


        // 通常モードのプレースメント復元
        pendingPlacements.clear();
        placementsTurned = tag.getBoolean("PlacementsTurned");
        placementsJoined = tag.getBoolean("PlacementsJoined");
        if (tag.contains("Placements")) {
            ListTag list = tag.getList("Placements", Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) {
                CompoundTag pt = list.getCompound(i);
                BlockPos pos = new BlockPos(pt.getInt("X"), pt.getInt("Y"), pt.getInt("Z"));
                BlockState bs = readBlockStateSafe(pt.getCompound("BlockState"));
                CompoundTag tileNbt = pt.contains("TileNbt") ? pt.getCompound("TileNbt") : null;
                pendingPlacements.add(new BlockPlacement(pos, bs, tileNbt));
            }
        }
        // Saved between a swap and its reading, or before the cannon forgot the one before (no such tag): what is loaded
        // can be another schematic's than the one in the slot. The next tick without a job reads it.
        if (!tag.getBoolean("SlotRead")) schematicSlotChanged = true;
        // A world saved before the cannon asked holds them, and the box. A job that runs or is paused keeps its own.
        if (state != State.RUNNING && state != State.PAUSED && hasUnplacedSchematic()) dropPlacements();
    }

    // ===== MenuProvider =====
    @Override
    public Component getDisplayName() {
        Block block = getBlockState().getBlock();
        if (block instanceof EnhancedSchematicCannonBlock) {
            return Component.translatable("block.advancedschematicannon.enhanced_schematic_cannon");
        }
        return Component.translatable("block.advancedschematicannon.emc_schematic_cannon");
    }

    @Nullable
    @Override
    
    public AbstractContainerMenu createMenu(int containerId, Inventory inventory, Player player) {
        if (player instanceof ServerPlayer serverPlayer) {
            // 非公開の砲は所有者と op にしか開かない (CannonOwnership.mayUse)。両ブロックの
            // useWithoutItem はこの provider で開くので、開く経路はすべてここを通る。null は何も開かない。
            if (!mayUse(serverPlayer)) {
                refuse(serverPlayer, "message.advancedschematicannon.cannon_private");
                return null;
            }
            // 開いても所有者は変わらない (CannonOwnership.used)。所有者の無い砲だけ開いた人のものになる。
            // 2026-10-07 までは待機中に開いた人が所有者になり、非公開が効かず、次のジョブもその人の EMC で動いていた。
            this.ownerUUID = CannonOwnership.used(ownerUUID, serverPlayer.getUUID());
            setChanged();
            // EMC 表示は閲覧者自身のものを表示しても害はないが、ジョブ稼働中は owner の
            // 残高を維持したいので owner==viewer のときだけ更新する。
            if (ownerUUID.equals(serverPlayer.getUUID())) {
                updateCachedEmc(serverPlayer);
            }
            syncToClient();
        }
        return new EMCSchematicCannonMenu(containerId, inventory, this);
    }

    public record BlockPlacement(BlockPos pos, BlockState state, @Nullable CompoundTag nbt) {
        public BlockPlacement(BlockPos pos, BlockState state) {
            this(pos, state, null);
        }
    }
}
