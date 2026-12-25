package com.example.advancedschematicannon.gui;

import com.manta.api.controller.NumberWheelInput;
import com.manta.api.controller.OverlayController;
import com.manta.api.controller.PixelScrollViewport;
import com.manta.api.controller.TileGrid;
import com.manta.api.controller.ToggleSwitchController;
import com.manta.api.hud.HintRegistry;
import com.manta.api.hud.HintToggleHelper;
import com.manta.api.screen.JsonLayoutScreen;
import com.manta.api.screen.PageLayer;
import com.manta.api.state.BoolSlot;
import com.manta.api.state.ColorSlot;
import com.manta.api.state.IconSlot;
import com.manta.api.state.MantaState;
import com.manta.api.state.NumberSlot;
import com.manta.api.state.TextSlot;
import com.example.advancedschematicannon.AdvancedSchematicCannon;
import com.example.advancedschematicannon.block.CannonOwnership;
import com.example.advancedschematicannon.block.EMCSchematicCannonBlockEntity;
import com.example.advancedschematicannon.block.EMCSchematicCannonBlockEntity.FillerModule;
import com.example.advancedschematicannon.block.EMCSchematicCannonBlockEntity.ReplaceMode;
import com.example.advancedschematicannon.block.EMCSchematicCannonBlockEntity.StorageMode;
import com.example.advancedschematicannon.block.NeededItem;
import com.example.advancedschematicannon.integration.ProjectEBridge;
import com.example.advancedschematicannon.network.CannonData;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 概略図砲の管理画面 (MantaUI)。旧 {@code EMCSchematicCannonScreen}
 * ({@code AbstractContainerScreen} + gen2 テクスチャ + 自前 widget 8 クラス) の置き換え。
 *
 * <h2>旧実装からの対応</h2>
 * <ul>
 *   <li>設定 / 速度 / 情報の張り出しタブ 3 枚 → 1 枚の dialog に集約。情報は overlay。</li>
 *   <li>PNG ボタン 14 種 → registry icon (R4.23.1)。</li>
 *   <li>{@code [ON]/[OFF]} 相当のトグル 4 種 → {@link ToggleSwitchController} (R4.14.0)。</li>
 *   <li>ストレージモードのクリック循環 → 値 div の hover + wheel (R4.13.0.8)。</li>
 *   <li>速度スライダー → wheel 入力 (R4.13.0 / {@link NumberWheelInput})。</li>
 *   <li>ブロック一覧の自前スクロール → {@link PixelScrollViewport} + {@link TileGrid}
 *       (R4.19.1 / R4.21.1)。</li>
 * </ul>
 *
 * <h2>サーバー同期</h2>
 * 旧実装と同じ二段構え (R4.9.1): 操作したら即 payload を送り、同時にローカル値も更新する。
 * {@link #syncCooldown} の間はサーバー値でローカルを上書きしない — 短くすると
 * 「動かしたつもりが戻る」が再発する (旧実装のコメントに記録されていた実害)。
 */
@OnlyIn(Dist.CLIENT)
public class EMCSchematicCannonScreenV2 extends JsonLayoutScreen<EMCSchematicCannonMenu>
        implements com.manta.api.wiki.WikiLocalMenu {

    /** Every value on this screen's pages is pushed (MANTA_7_CONCEPT §4.2): a page asks it nothing. */
    @Override
    protected boolean pushOnly() {
        return true;
    }

    private static final String LAYOUT = "layouts/emc-schematic-cannon.json";

    /** progress bar の内側幅 (track w=238 - border 1*2)。 */
    private static final int PROGRESS_INNER_W = 236;
    /** FE bar の内側幅 (track w=104 - border 1*2)。 */
    private static final int FE_INNER_W = 102;

    private static final int GRID_COLS = 4;
    /** 2026-08-02: 13 → 16。インベントリを上げて空いたクリアランスぶん増設した。 */
    private static final int GRID_ROWS = 16;
    private static final int CELL = 18;
    /** scrollbar track の内側高さ (track h=288 - border 1*2)。 */
    private static final int SCROLL_TRACK_INNER_H = 286;

    /** モードボタンの layout 座標 (option strip をその真下へ出すため)。 */
    private static final int MODE_BTN_X = 100;
    private static final int MODE_BTN_Y = 180;
    private static final int MODE_BTN_H = 24;

    // ===== ローカル状態 (サーバーへ送る値の source of truth) =====
    private ReplaceMode replaceMode;
    private boolean skipMissing;
    private boolean protectBlockEntities;
    private boolean useEmc;
    private boolean reuseSchematic;
    private boolean previewVisible;
    private StorageMode storageMode;
    private boolean fillerMode;
    private FillerModule fillerModule;
    private boolean publicAccess;

    private int syncCooldown = 0;

    // ===== controllers =====
    private final ToggleSwitchController skipMissingToggle;
    private final ToggleSwitchController protectBeToggle;
    private final ToggleSwitchController reuseToggle;
    private final ToggleSwitchController previewToggle;
    private final ToggleSwitchController emcToggle;
    private final NumberWheelInput speedInput;
    private final PixelScrollViewport blockScroll;
    private final OverlayController optionStrip = new OverlayController();

    /** 直近フレームの一覧描画範囲。tooltip の hit-test を描画と同じ幾何で行うため。 */
    private TileGrid blockGrid;
    private int blockGridX, blockGridY;

    // ===== Manta 7 push (Phase 4, consumer slices 1 to 4, 2026-09-23) =====
    // Every value of both pages is WRITTEN here, once per tick and on every local change, instead
    // of being asked for on every frame: the screen overrides no getDynamic* at all. A text slot is
    // named by the node's textKey since Manta 7 Phase 3 - `asc-mode-label`, not the node's class -
    // and an icon's by its iconKey since Phase 4 slice 4, so the handle names below are the keys
    // of emc-schematic-cannon.json; a dynamic box is a NUMBER slot named by its dynamicX/Y/W/H
    // since Phase 4 slice 3. The hint toggle (its colours and its knob's x), the entrance
    // animations and the toggle transitions are the framework's: the base screen pushes them
    // (FrameworkState, slice 4). The screen declares its text keyed (textByKeyOnly), so Manta 6
    // stops asking every class-only node for text each frame. Handles are taken in pageOpened,
    // so the first frame already carries the push.
    private MantaState pushed;
    private ColorSlot pOwnerBorder, pStatusColor, pPlay, pPause, pStop,
            pReuseTrack, pReuseKnob, pPreviewTrack, pPreviewKnob, pEmcTrack, pEmcKnob;
    private IconSlot iStorage, iMode, iModeOpt;
    private BoolSlot pFuelVisible, pOwnerFaceEmpty, pBlockListVisible, pBlockScrollbarVisible;
    private TextSlot tTitle, tMaterials, tStatus, tProgress, tRemaining, tMissing,
            tFeLabel, tEmcLabel, tSpeed, tStorage, tModeLabel, tModeSummary;
    private NumberSlot nProgressFill, nFeFill, nThumbH, nThumbY, nReuseKnobX, nPreviewKnobX, nEmcKnobX;
    /** The knobs' and the thumb's declared positions, read off the layout once: what the pull was handed as its default. */
    private int reuseKnobX0, previewKnobX0, emcKnobX0, thumbY0;
    private MantaState pushedOverlay;
    private ColorSlot oDontReplace, oReplaceSolid, oReplaceAny, oReplaceEmpty,
            oFill, oErase, oRemove, oWall, oTower, oBox, oCircleWall,
            oSkipMissingTrack, oSkipMissingKnob, oProtectBeTrack, oProtectBeKnob;
    private BoolSlot oSchematicMode, oFillerMode;
    private NumberSlot nSkipMissingKnobX, nProtectBeKnobX;
    /** The two knobs' declared positions in the option strip's document, read off it when the strip opens. */
    private int skipMissingKnobX0, protectBeKnobX0;

    public EMCSchematicCannonScreenV2(EMCSchematicCannonMenu menu, Inventory inv, Component title) {
        super(menu, inv, title);

        this.replaceMode = menu.getReplaceMode();
        this.skipMissing = menu.isSkipMissing();
        this.protectBlockEntities = menu.isSkipTileEntities();
        this.useEmc = menu.isUseEmc();
        this.reuseSchematic = menu.isReuseSchematic();
        this.previewVisible = menu.isPreviewVisible();
        this.storageMode = menu.getStorageMode();
        this.fillerMode = menu.isFillerMode();
        this.fillerModule = menu.getFillerModule();
        this.publicAccess = menu.isPublicAccess();

        this.skipMissingToggle = new ToggleSwitchController(
                "asc-skip-missing-toggle-track", "asc-skip-missing-toggle-knob",
                () -> skipMissing, v -> { skipMissing = v; sendAllSettings(); })
                .aliasClasses("asc-skip-missing-toggle");
        this.protectBeToggle = new ToggleSwitchController(
                "asc-protect-be-toggle-track", "asc-protect-be-toggle-knob",
                () -> protectBlockEntities, v -> { protectBlockEntities = v; sendAllSettings(); })
                .aliasClasses("asc-protect-be-toggle");
        this.reuseToggle = new ToggleSwitchController(
                "asc-reuse-toggle-track", "asc-reuse-toggle-knob",
                () -> reuseSchematic, v -> { reuseSchematic = v; sendAllSettings(); })
                .aliasClasses("asc-reuse-toggle");
        this.previewToggle = new ToggleSwitchController(
                "asc-preview-toggle-track", "asc-preview-toggle-knob",
                () -> previewVisible, v -> {
            previewVisible = v;
            // クライアント側 BE へ即時反映 (描画遅延を防ぐ) — 旧実装と同じ。
            EMCSchematicCannonBlockEntity be = menu.getBlockEntity();
            if (be != null) be.setPreviewVisible(v);
            sendAllSettings();
        }).aliasClasses("asc-preview-toggle");
        this.emcToggle = new ToggleSwitchController(
                "asc-emc-toggle-track", "asc-emc-toggle-knob",
                () -> useEmc, v -> { useEmc = v; sendAllSettings(); })
                .aliasClasses("asc-emc-toggle")
                .enabledWhen(menu::supportsEmc);

        this.speedInput = new NumberWheelInput(
                Math.max(1, menu.getBlocksPerTick()), 1, 256, 1, "%.0f")
                .onChange(v -> sendAllSettings());

        this.blockScroll = new PixelScrollViewport(this::blockListContentHeight,
                GRID_ROWS * CELL);

        registerHints();
    }

    @Override
    protected String layoutJson() {
        return loadModResourceJson(AdvancedSchematicCannon.MOD_ID, LAYOUT);
    }

    /** 📖 で開く wiki ページ (R4.17.3)。assets/advancedschematicannon/wiki/ に実体がある。 */
    @Override
    protected String wikiPageId() { return "cannon/overview"; }

    // ================================================================= hints

    /**
     * R4.18.1: F1 ヒントは class 単位で登録するだけでよい (hover 検出は engine 側)。
     * 旧実装の per-widget tooltip はここへ集約した。
     */
    private void registerHints() {
        for (Map.Entry<String, String> e : HINTS.entrySet()) {
            HintRegistry.register(e.getKey(), e.getValue(), null);
        }
    }

    private static final Map<String, String> HINTS = new LinkedHashMap<>();

    static {
        HINTS.put("asc-play", "gui.advancedschematicannon.hint.start");
        HINTS.put("asc-pause", "gui.advancedschematicannon.hint.pause");
        HINTS.put("asc-stop", "gui.advancedschematicannon.hint.stop");
        HINTS.put("asc-wiki-btn", "gui.advancedschematicannon.hint.wiki");
        HINTS.put("asc-close", "gui.advancedschematicannon.hint.close");
        HINTS.put("hint-toggle-label", "gui.advancedschematicannon.hint.toggle");
        HINTS.put("asc-mode-btn", "gui.advancedschematicannon.mode.hint");
        HINTS.put("asc-owner-face-box", "gui.advancedschematicannon.hint.owner");
        HINTS.put("asc-owner-face-canvas", "gui.advancedschematicannon.hint.owner");
        HINTS.put("asc-dont-replace", "gui.advancedschematicannon.hint.dont_replace");
        HINTS.put("asc-replace-solid", "gui.advancedschematicannon.hint.replace_solid");
        HINTS.put("asc-replace-any", "gui.advancedschematicannon.hint.replace_any");
        HINTS.put("asc-replace-empty", "gui.advancedschematicannon.hint.replace_empty");
        HINTS.put("asc-filler-fill", "gui.advancedschematicannon.hint.filler_fill");
        HINTS.put("asc-filler-erase", "gui.advancedschematicannon.hint.filler_erase");
        HINTS.put("asc-filler-remove", "gui.advancedschematicannon.hint.filler_remove");
        HINTS.put("asc-filler-wall", "gui.advancedschematicannon.hint.filler_wall");
        HINTS.put("asc-filler-tower", "gui.advancedschematicannon.hint.filler_tower");
        HINTS.put("asc-filler-box", "gui.advancedschematicannon.hint.filler_box");
        HINTS.put("asc-filler-circle-wall", "gui.advancedschematicannon.hint.filler_circle_wall");
        HINTS.put("asc-skip-missing-toggle", "gui.advancedschematicannon.hint.skip_missing");
        HINTS.put("asc-protect-be-toggle", "gui.advancedschematicannon.hint.protect_be");
        HINTS.put("asc-reuse-toggle", "gui.advancedschematicannon.reuse.hint");
        HINTS.put("asc-preview-toggle", "gui.advancedschematicannon.visibility.hint");
        HINTS.put("asc-emc-toggle", "gui.advancedschematicannon.hint.emc");
        HINTS.put("asc-speed-val", "gui.advancedschematicannon.speed.hint");
        HINTS.put("asc-storage-val", "gui.advancedschematicannon.storage.hint");
    }

    // ================================================================= dynamic text

    // getDynamicText: gone. The twelve text slots and the three icons are pushed - see pushAll();
    // the expressions moved into the helpers below unchanged.

    /** The mode button's glyph: which of the two modes is on. */
    private String modeIcon() {
        return fillerMode ? "manta:layout-grid" : "manta:file-text";
    }

    /** The detail chosen in the strip, beside the mode button: the same icon the strip shows. */
    private String modeOptIcon() {
        return fillerMode ? fillerModuleIcon() : replaceModeIcon();
    }

    private String storageIcon() {
        return switch (storageMode) {
            case AE_AND_CHEST -> "manta:layers";
            case AE_ONLY -> "manta:database";
            case CHEST_ONLY -> "manta:archive";
        };
    }

    // ----- the pushed texts, from the same expressions the pull answered with -----

    private String materialsLabel() {
        return Component.translatable(fillerMode && !isRemovalMode()
                ? "gui.advancedschematicannon.filler.item_slot"
                : "gui.advancedschematicannon.block_list").getString();
    }

    private String progressText() {
        int total = menu.getTotalBlocks();
        if (total <= 0) return "";
        return String.format("%d/%d (%.0f%%)",
                menu.getPlacedBlocks(), total, menu.getProgress() * 100);
    }

    private String remainingText() {
        int remaining = menu.getTotalBlocks() - menu.getPlacedBlocks();
        if (remaining <= 0) return "";
        return Component.translatable(
                "gui.advancedschematicannon.remaining", remaining).getString();
    }

    /** The red line under the status: the block a job waits for, or what a schematic nobody has placed needs. */
    private String missingText() {
        String missing = missingBlockName();
        if (missing != null) {
            return Component.translatable("gui.advancedschematicannon.missing")
                    .getString() + " " + missing;
        }
        EMCSchematicCannonBlockEntity be = menu.getBlockEntity();
        if (!canStop() && be != null && be.hasUnplacedSchematic()) {
            return Component.translatable("gui.advancedschematicannon.schematic_unplaced").getString();
        }
        return "";
    }

    private String feLabel() {
        return formatNumber(menu.getEnergy()) + " / "
                + formatNumber(menu.getMaxEnergy()) + " FE";
    }

    private String emcLabel() {
        return menu.supportsEmc() ? "EMC: " + formatNumber(menu.getPlayerEmc()) : "";
    }

    /** モード名だけ。細目 (置換モード / モジュール) はモードボタン右側の icon と asc-mode-summary が示す。 */
    private String modeName() {
        return Component.translatable(fillerMode
                ? "gui.advancedschematicannon.mode.filler"
                : "gui.advancedschematicannon.mode.schematic").getString();
    }

    private String statusKey() {
        return switch (menu.getCannonState()) {
            case IDLE -> "gui.advancedschematicannon.status.idle";
            case RUNNING -> "gui.advancedschematicannon.status.running";
            case PAUSED -> "gui.advancedschematicannon.status.paused";
            case FINISHED -> "gui.advancedschematicannon.status.finished";
            case ERROR -> "gui.advancedschematicannon.status.error";
        };
    }

    private String replaceModeIcon() {
        return switch (replaceMode) {
            case DONT_REPLACE -> "manta:ban";
            case REPLACE_SOLID -> "manta:replace";
            case REPLACE_ANY -> "manta:replace-all";
            case REPLACE_EMPTY -> "manta:square-dashed";
        };
    }

    private String fillerModuleIcon() {
        return switch (fillerModule) {
            case FILL -> "manta:paint-bucket";
            case ERASE -> "manta:eraser";
            case REMOVE -> "manta:pickaxe";
            case WALL -> "manta:brick-wall";
            case TOWER -> "manta:tower-control";
            case BOX -> "manta:box";
            case CIRCLE_WALL -> "manta:circle-dashed";
        };
    }

    private String replaceModeKey() {
        return switch (replaceMode) {
            case DONT_REPLACE -> "gui.advancedschematicannon.settings.dont_replace";
            case REPLACE_SOLID -> "gui.advancedschematicannon.settings.replace_solid";
            case REPLACE_ANY -> "gui.advancedschematicannon.settings.replace_any";
            case REPLACE_EMPTY -> "gui.advancedschematicannon.settings.replace_empty";
        };
    }

    private String fillerModuleKey() {
        return switch (fillerModule) {
            case FILL -> "gui.advancedschematicannon.filler.fill";
            case ERASE -> "gui.advancedschematicannon.filler.erase";
            case REMOVE -> "gui.advancedschematicannon.filler.remove";
            case WALL -> "gui.advancedschematicannon.filler.wall";
            case TOWER -> "gui.advancedschematicannon.filler.tower";
            case BOX -> "gui.advancedschematicannon.filler.box";
            case CIRCLE_WALL -> "gui.advancedschematicannon.filler.circle_wall";
        };
    }

    /** 撤去モードでは「搬入先」の意味になるので別キーを使う (旧実装の分岐を維持)。 */
    private String storageKey() {
        if (isRemovalMode()) {
            return storageMode == StorageMode.AE_ONLY
                    ? "gui.advancedschematicannon.storage.insert_ae"
                    : "gui.advancedschematicannon.storage.insert_chest";
        }
        return switch (storageMode) {
            case AE_AND_CHEST -> "gui.advancedschematicannon.storage.ae_chest";
            case AE_ONLY -> "gui.advancedschematicannon.storage.ae_only";
            case CHEST_ONLY -> "gui.advancedschematicannon.storage.chest_only";
        };
    }

    private String missingBlockName() {
        EMCSchematicCannonBlockEntity be = menu.getBlockEntity();
        if (be == null) return null;
        String missing = be.getMissingBlockName();
        if (missing == null || missing.isEmpty()) return null;
        ItemStack stack = itemFromRegistryName(missing);
        if (!stack.isEmpty()) return stack.getHoverName().getString();
        return missing.contains(":") ? missing.substring(missing.indexOf(':') + 1) : missing;
    }

    // ================================================================= dynamic numbers

    // getDynamicNumber: gone. The seven dynamic boxes of the main page (the two fills, the
    // thumb's y and h, the three knobs' x) are pushed - see pushAll(); the hint toggle's knob is
    // pushed by the base screen (FrameworkState). The skip-missing and protect-be knobs are the
    // option strip's - see pushOverlay().

    private int blockThumbH() {
        // ピクセル単位の thumb 高さ。 式は `ScrollViewport.thumbH` が持つ
        // (見えている高さ = GRID_ROWS * CELL、 中身の高さ = content)。
        return com.manta.api.controller.ScrollViewport.thumbH(
                SCROLL_TRACK_INNER_H, 12, GRID_ROWS * CELL, blockListContentHeight());
    }

    // ================================================================= dynamic colors

    private static final int ON = 0xFF66BB6A;      // 選択中 (§7 palette: 確定 / ON)
    private static final int OFF = 0xFF888888;     // 非選択
    private static final int DISABLED = 0xFF555555;

    // getDynamicColor: gone. Every colour key of both layouts is pushed - see pushAll() /
    // pushOverlay(); the hint toggle's two colours by the base screen (FrameworkState).

    private static int sel(boolean active) { return active ? ON : OFF; }

    private int statusColor() {
        return switch (menu.getCannonState()) {
            case IDLE -> 0xFFAAAAAA;
            case RUNNING -> 0xFF66BB6A;
            case PAUSED -> 0xFFFFD54F;
            case FINISHED -> 0xFF66BB6A;
            case ERROR -> 0xFFEF5350;
        };
    }

    // ================================================================= push (Manta 7)

    /**
     * The page has just opened: take the handles of ITS slots (a name the layout does not declare
     * is refused here, not answered with a default) and push once, so the first frame carries the
     * values. The option strip is a new page every time it opens.
     */
    @Override
    protected void pageOpened(Object page, PageLayer layer) {
        if (layer == PageLayer.PRIMARY) {
            pushed = MantaState.of(page);
            pOwnerBorder = pushed.color("asc-owner-border");
            pStatusColor = pushed.color("asc-status-color");
            pPlay = pushed.color("asc-play-color");
            pPause = pushed.color("asc-pause-color");
            pStop = pushed.color("asc-stop-color");
            pReuseTrack = pushed.color("asc-reuse-toggle-bg");
            pReuseKnob = pushed.color("asc-reuse-knob-bg");
            pPreviewTrack = pushed.color("asc-preview-toggle-bg");
            pPreviewKnob = pushed.color("asc-preview-knob-bg");
            pEmcTrack = pushed.color("asc-emc-toggle-bg");
            pEmcKnob = pushed.color("asc-emc-knob-bg");
            iStorage = pushed.icon("asc-storage-icon");
            iMode = pushed.icon("asc-mode-icon");
            iModeOpt = pushed.icon("asc-mode-opt-icon");
            pFuelVisible = pushed.bool("asc-fuel-visible");
            pOwnerFaceEmpty = pushed.bool("asc-owner-face-empty");
            pBlockListVisible = pushed.bool("asc-block-list-visible");
            pBlockScrollbarVisible = pushed.bool("asc-block-scrollbar-visible");
            tTitle = pushed.text("asc-title");
            tMaterials = pushed.text("asc-materials-label");
            tStatus = pushed.text("asc-status");
            tProgress = pushed.text("asc-progress-text");
            tRemaining = pushed.text("asc-remaining");
            tMissing = pushed.text("asc-missing");
            tFeLabel = pushed.text("asc-fe-label");
            tEmcLabel = pushed.text("asc-emc-label");
            tSpeed = pushed.text("asc-speed-val");
            tStorage = pushed.text("asc-storage-val");
            tModeLabel = pushed.text("asc-mode-label");
            tModeSummary = pushed.text("asc-mode-summary");
            nProgressFill = pushed.number("asc-progress-fill");
            nFeFill = pushed.number("asc-fe-fill");
            nThumbH = pushed.number("asc-block-thumb-h");
            nThumbY = pushed.number("asc-block-thumb-y");
            nReuseKnobX = pushed.number("asc-reuse-knob-x");
            nPreviewKnobX = pushed.number("asc-preview-knob-x");
            nEmcKnobX = pushed.number("asc-emc-knob-x");
            reuseKnobX0 = declared("asc-reuse-toggle-knob", "x");
            previewKnobX0 = declared("asc-preview-toggle-knob", "x");
            emcKnobX0 = declared("asc-emc-toggle-knob", "x");
            thumbY0 = declared("asc-block-scrollbar-thumb", "y");
            pushed.textByKeyOnly();
            pushAll();
        } else if (layer == PageLayer.OVERLAY) {
            pushedOverlay = MantaState.of(page);
            oDontReplace = pushedOverlay.color("asc-dont-replace-color");
            oReplaceSolid = pushedOverlay.color("asc-replace-solid-color");
            oReplaceAny = pushedOverlay.color("asc-replace-any-color");
            oReplaceEmpty = pushedOverlay.color("asc-replace-empty-color");
            oFill = pushedOverlay.color("asc-filler-fill-color");
            oErase = pushedOverlay.color("asc-filler-erase-color");
            oRemove = pushedOverlay.color("asc-filler-remove-color");
            oWall = pushedOverlay.color("asc-filler-wall-color");
            oTower = pushedOverlay.color("asc-filler-tower-color");
            oBox = pushedOverlay.color("asc-filler-box-color");
            oCircleWall = pushedOverlay.color("asc-filler-circle-wall-color");
            oSchematicMode = pushedOverlay.bool("asc-schematic-mode");
            oFillerMode = pushedOverlay.bool("asc-filler-mode");
            oSkipMissingTrack = pushedOverlay.color("asc-skip-missing-toggle-bg");
            oSkipMissingKnob = pushedOverlay.color("asc-skip-missing-knob-bg");
            oProtectBeTrack = pushedOverlay.color("asc-protect-be-toggle-bg");
            oProtectBeKnob = pushedOverlay.color("asc-protect-be-knob-bg");
            nSkipMissingKnobX = pushedOverlay.number("asc-skip-missing-knob-x");
            nProtectBeKnobX = pushedOverlay.number("asc-protect-be-knob-x");
            com.google.gson.JsonObject strip = com.google.gson.JsonParser.parseString(
                    loadModResourceJson(AdvancedSchematicCannon.MOD_ID, OPTIONS_LAYOUT)).getAsJsonObject();
            skipMissingKnobX0 = declared(strip, "asc-skip-missing-toggle-knob", "x");
            protectBeKnobX0 = declared(strip, "asc-protect-be-toggle-knob", "x");
            pushOverlay();
        }
    }

    // ================================================================= dynamic bools

    // getDynamicBool: gone. The four visibleKeys of the main page and the two of the option
    // strip are pushed - see pushAll() / pushOverlay().

    /** Every pushed value of the main page, from the same expressions the pull answered with. An unchanged value costs nothing. */
    private void pushAll() {
        if (pushed != null && pushed.isOpen()) {
            pushed.set(pOwnerBorder, publicAccess ? 0xFF66BB6A : 0xFFEF5350);
            pushed.set(pStatusColor, statusColor());
            pushed.set(pPlay, canPlay() ? ON : DISABLED);
            pushed.set(pPause, canPause() ? 0xFFFFD54F : DISABLED);
            pushed.set(pStop, canStop() ? 0xFFEF5350 : DISABLED);
            pushed.set(pReuseTrack, reuseToggle.trackBg());
            pushed.set(pReuseKnob, reuseToggle.knobBg());
            pushed.set(pPreviewTrack, previewToggle.trackBg());
            pushed.set(pPreviewKnob, previewToggle.knobBg());
            pushed.set(pEmcTrack, emcToggle.trackBg());
            pushed.set(pEmcKnob, emcToggle.knobBg());
            pushed.set(iStorage, storageIcon());
            pushed.set(iMode, modeIcon());
            pushed.set(iModeOpt, modeOptIcon());
            pushed.set(pFuelVisible, menu.supportsEmc());
            pushed.set(pOwnerFaceEmpty, ownerUuid() == null);
            boolean list = !fillerMode || isRemovalMode();
            pushed.set(pBlockListVisible, list);
            pushed.set(pBlockScrollbarVisible, list && blockScroll.needsScrollbar());
            pushed.set(tTitle, this.title.getString());
            pushed.set(tMaterials, materialsLabel());
            pushed.set(tStatus, Component.translatable(statusKey()).getString());
            pushed.set(tProgress, progressText());
            pushed.set(tRemaining, remainingText());
            pushed.set(tMissing, missingText());
            pushed.set(tFeLabel, feLabel());
            pushed.set(tEmcLabel, emcLabel());
            pushed.set(tSpeed, String.valueOf(blocksPerTick()));
            pushed.set(tStorage, Component.translatable(storageKey()).getString());
            pushed.set(tModeLabel, modeName());
            pushed.set(tModeSummary, modeName());
            pushed.set(nProgressFill, com.manta.api.render.Gauge.fillWidth(PROGRESS_INNER_W, menu.getProgress()));
            int maxEnergy = menu.getMaxEnergy();
            pushed.set(nFeFill, maxEnergy <= 0 ? 0
                    : com.manta.api.render.Gauge.fillWidth(FE_INNER_W, (float) menu.getEnergy() / maxEnergy));
            pushed.set(nThumbH, blockThumbH());
            pushed.set(nThumbY, blockScroll.thumbY(thumbY0, SCROLL_TRACK_INNER_H, blockThumbH()));
            pushed.set(nReuseKnobX, reuseToggle.knobX(reuseKnobX0));
            pushed.set(nPreviewKnobX, previewToggle.knobX(previewKnobX0));
            pushed.set(nEmcKnobX, emcToggle.knobX(emcKnobX0));
        }
        pushOverlay();
    }

    /**
     * The integer {@code property} the layout declares on the first node carrying {@code className}
     * - the static value the pull used to be handed as its default, read off the same document
     * rather than copied into this file.
     */
    private int declared(String className, String property) {
        return declared(JsonLayoutScreen.layoutOf(this), className, property);
    }

    /** {@link #declared(String, String)} in the given document - the option strip's, for its two knobs. */
    private static int declared(com.google.gson.JsonObject root, String className, String property) {
        java.util.ArrayDeque<com.google.gson.JsonObject> queue = new java.util.ArrayDeque<>();
        if (root != null) queue.add(root);
        while (!queue.isEmpty()) {
            com.google.gson.JsonObject node = queue.poll();
            com.google.gson.JsonElement classes = node.get("classes");
            if (classes != null && classes.isJsonArray()) {
                for (com.google.gson.JsonElement c : classes.getAsJsonArray()) {
                    if (c.isJsonPrimitive() && className.equals(c.getAsString())) {
                        com.google.gson.JsonElement v = node.get(property);
                        return v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber() ? v.getAsInt() : 0;
                    }
                }
            }
            for (String branch : new String[] {"children", "template"}) {
                com.google.gson.JsonElement kids = node.get(branch);
                if (kids == null) continue;
                if (kids.isJsonArray()) {
                    for (com.google.gson.JsonElement k : kids.getAsJsonArray()) {
                        if (k.isJsonObject()) queue.add(k.getAsJsonObject());
                    }
                } else if (kids.isJsonObject()) {
                    queue.add(kids.getAsJsonObject());
                }
            }
        }
        throw new IllegalStateException("no node carries class '" + className + "' in the cannon layout");
    }

    private void pushOverlay() {
        if (pushedOverlay == null || !pushedOverlay.isOpen()) return;
        pushedOverlay.set(oDontReplace, sel(replaceMode == ReplaceMode.DONT_REPLACE));
        pushedOverlay.set(oReplaceSolid, sel(replaceMode == ReplaceMode.REPLACE_SOLID));
        pushedOverlay.set(oReplaceAny, sel(replaceMode == ReplaceMode.REPLACE_ANY));
        pushedOverlay.set(oReplaceEmpty, sel(replaceMode == ReplaceMode.REPLACE_EMPTY));
        pushedOverlay.set(oFill, sel(fillerModule == FillerModule.FILL));
        pushedOverlay.set(oErase, sel(fillerModule == FillerModule.ERASE));
        pushedOverlay.set(oRemove, sel(fillerModule == FillerModule.REMOVE));
        pushedOverlay.set(oWall, sel(fillerModule == FillerModule.WALL));
        pushedOverlay.set(oTower, sel(fillerModule == FillerModule.TOWER));
        pushedOverlay.set(oBox, sel(fillerModule == FillerModule.BOX));
        pushedOverlay.set(oCircleWall, sel(fillerModule == FillerModule.CIRCLE_WALL));
        pushedOverlay.set(oSchematicMode, !fillerMode);
        pushedOverlay.set(oFillerMode, fillerMode);
        pushedOverlay.set(oSkipMissingTrack, skipMissingToggle.trackBg());
        pushedOverlay.set(oSkipMissingKnob, skipMissingToggle.knobBg());
        pushedOverlay.set(nSkipMissingKnobX, skipMissingToggle.knobX(skipMissingKnobX0));
        pushedOverlay.set(oProtectBeTrack, protectBeToggle.trackBg());
        pushedOverlay.set(oProtectBeKnob, protectBeToggle.knobBg());
        pushedOverlay.set(nProtectBeKnobX, protectBeToggle.knobX(protectBeKnobX0));
    }

    // ================================================================= clicks

    @Override
    public void onElementClick(String[] classes, int mouseX, int mouseY) {
        // A hint-toggle click never reaches this method in the client: the base hands it to the
        // registered HintBridge first (JsonLayoutScreen.onElementClick) and returns. Its colours
        // and its knob's x are the base screen's to push, every frame (FrameworkState), so all
        // three move on the frame after the click.
        if (HintToggleHelper.handleClick(classes)) return;
        if (reuseToggle.handleClick(classes)) return;
        if (previewToggle.handleClick(classes)) return;
        if (emcToggle.handleClick(classes)) return;

        for (String c : classes) {
            switch (c) {
                case "mc-popup-close": onClose(); return;
                case "asc-mode-btn": optionStrip.toggle(); return;

                // 実クリックは **innermost の要素** に来る (TSU の owner-face も同じ理由で
                // box / canvas の両方を受けている)。外枠の class だけ見ていると
                // 顔の上を押しても何も起きない — 実機で「切り替えられない」として出た。
                case "asc-owner-face-box":
                case "asc-owner-face-fallback":
                case "asc-owner-face-canvas":
                    // 公開設定を変えられるのは所有者と op だけ (server 側も同じ判定をする)。
                    // 所有者でないときも click は消費する — 背後へ落とさない (R6.0.1)。
                    if (isOwnerClient()) {
                        publicAccess = !publicAccess;
                        sendAllSettings();
                    }
                    return;

                case "asc-play": onPlayPressed(); return;
                case "asc-pause": onPausePressed(); return;
                case "asc-stop": onStopPressed(); return;
                default: break;
            }
        }
    }

    /**
     * overlay 上のクリック。基底は overlay を先に見て、true を返せば main へ落とさない。
     *
     * <p>閉じるボタンに {@code mc-popup-close} を<b>使わない</b> — あれは基底が拾って
     * {@code onClose()} を呼ぶ = <b>画面ごと閉じる</b>ので、sub UI の × としては誤り。
     */
    @Override
    protected boolean handleOverlayClick(String[] classes, int mouseX, int mouseY, int button) {
        // The two switches of the schematic mode sit in the strip beside the replace modes (as in the settings tab
        // before the Manta rebuild); a flip leaves the strip open, so the knob is seen to move.
        if (skipMissingToggle.handleClick(classes)) return true;
        if (protectBeToggle.handleClick(classes)) return true;
        for (String c : classes) {
            switch (c) {

                case "asc-dont-replace": setReplaceMode(ReplaceMode.DONT_REPLACE); return true;
                case "asc-replace-solid": setReplaceMode(ReplaceMode.REPLACE_SOLID); return true;
                case "asc-replace-any": setReplaceMode(ReplaceMode.REPLACE_ANY); return true;
                case "asc-replace-empty": setReplaceMode(ReplaceMode.REPLACE_EMPTY); return true;

                case "asc-filler-fill": setFillerModule(FillerModule.FILL); return true;
                case "asc-filler-erase": setFillerModule(FillerModule.ERASE); return true;
                case "asc-filler-remove": setFillerModule(FillerModule.REMOVE); return true;
                case "asc-filler-wall": setFillerModule(FillerModule.WALL); return true;
                case "asc-filler-tower": setFillerModule(FillerModule.TOWER); return true;
                case "asc-filler-box": setFillerModule(FillerModule.BOX); return true;
                case "asc-filler-circle-wall":
                    setFillerModule(FillerModule.CIRCLE_WALL); return true;
                default: break;
            }
        }
        return false;
    }

    private void setFillerMode(boolean filler) {
        if (fillerMode == filler) return;
        fillerMode = filler;
        // 開いたままだと「切り替えた瞬間に中身が別モードの細目へ差し替わる」ので畳む。
        optionStrip.setOpen(false);
        sendAllSettings();
    }

    private void setReplaceMode(ReplaceMode m) {
        replaceMode = m;
        optionStrip.setOpen(false);
        sendAllSettings();
    }

    private void setFillerModule(FillerModule m) {
        fillerModule = m;
        optionStrip.setOpen(false);
        sendAllSettings();
    }

    // ================================================================= wheel

    @Override
    public boolean onElementWheel(String[] classes, String key,
                                   int mouseX, int mouseY, double scrollY) {
        switch (key) {
            case "asc-mode-val":
                // R4.13.0.8: 固定選択肢の循環はホイール。モード本体はここで切り替わり、
                // クリックは「今のモードの細目」を出す側 (option strip) に割り当ててある。
                setFillerMode(!fillerMode);
                return true;
            case "asc-speed-val":
                return speedInput.handleWheel(scrollY);
            case "asc-storage-val": {
                if (!ae2Available()) return true;   // consume: click-through 防止 (R6.0.1 と同趣旨)
                StorageMode[] all = isRemovalMode()
                        ? new StorageMode[]{StorageMode.AE_ONLY, StorageMode.CHEST_ONLY}
                        : StorageMode.values();
                int idx = 0;
                for (int i = 0; i < all.length; i++) if (all[i] == storageMode) idx = i;
                int dir = scrollY > 0 ? 1 : -1;
                storageMode = all[((idx + dir) % all.length + all.length) % all.length];
                sendAllSettings();
                return true;
            }
            case "block-list-scroll":
                blockScroll.scroll((int) (-scrollY * CELL));
                return true;
            default:
                return false;
        }
    }

    /** The block list's thumb, grabbed and dragged (Manta 2.87.0's dragThumb, R4.19.5). */
    @Override
    public boolean onElementDrag(String[] classes, String key, int mouseX, int mouseY,
                                 int elementX, int elementY, int elementW, int elementH, boolean pressed) {
        if ("asc-block-thumb-drag".equals(key)) {
            return blockScroll.dragThumb(mouseY, pressed);
        }
        return super.onElementDrag(classes, key, mouseX, mouseY, elementX, elementY, elementW, elementH, pressed);
    }

    /**
     * option strip はモードボタンの真下に出す (「クリックすると設定アイコンが下に出現する」)。
     *
     * <p>screen 座標へは {@code dialogLocalToScreen*} で変換する — この基底は dialog を
     * viewport 中心 pivot で auto-scale するので、layout 座標をそのまま画面座標として
     * 使うと縮尺 != 1 でずれる (overlay_coord_gate が禁じている手計算)。
     * 情報 overlay は既定の中央配置のままにするので null を返す。
     */
    @Override
    protected int[] overlayDefaultPosition(int overlayW, int overlayH) {
        if (!optionStrip.isOpen()) return null;
        return new int[]{
                dialogLocalToScreenX(MODE_BTN_X),
                dialogLocalToScreenY(MODE_BTN_Y + MODE_BTN_H + 2)};
    }

    // ================================================================= canvas

    @Override
    public void drawCanvas(GuiGraphics g, String[] classes, String key,
                            int x, int y, int w, int h, int mouseX, int mouseY) {
        if ("owner-face".equals(key)) {
            // UUID は BE の getUpdateTag 経由でクライアントにも来ている (§5.1 対応済み)。
            if (ownerUuid() != null) {
                com.manta.api.hud.OwnerFacePainter.draw(g, x, y, w, h, ownerUuid());
            }
            return;
        }
        if (!"block-list".equals(key)) return;

        blockGridX = x;
        blockGridY = y;
        blockGrid = new TileGrid(x, y, GRID_COLS, CELL, CELL, CELL, CELL);

        List<Map.Entry<String, Integer>> entries = blockEntries();
        if (entries.isEmpty()) return;

        boolean inRemoval = isRemovalMode();
        int offset = blockScroll.offset();

        // **enableScissor は使わない。** GuiGraphics.enableScissor は pose を考慮しない
        // (Manta 自身が ScissorNode / GuiDrawSurface で「1.21 quirk」として明記している) ので、
        // ここへ layout 座標を渡すと dialog の scale+translate ぶんズレた矩形で切られ、
        // **一覧も下の枠もまとめて消える** (実機で発生: データはあるので tooltip だけ出た)。
        //
        // 行の cull だけで足りる: スクロール量は常に CELL 単位で、offset も
        // [0, contentHeight - viewportHeight] (どちらも CELL の倍数) に clamp されるため、
        // 半端な高さの行は原理的に出ない。
        for (int i = 0; i < entries.size(); i++) {
            int tileY = blockGrid.tileY(i, offset);
            // R4.21.2: render 側の cull を click 側にも同じ述語で適用する (下の hitTest 参照)。
            if (tileY + CELL <= y || tileY >= y + h) continue;
            int tileX = blockGrid.tileX(i);

            Map.Entry<String, Integer> entry = entries.get(i);
            ItemStack stack = itemFromRegistryName(entry.getKey());
            if (!stack.isEmpty()) {
                g.renderItem(stack, tileX, tileY);
                if (!inRemoval) {
                    String count = formatCount(entry.getValue());
                    int tw = com.manta.api.text.MantaText.uiWidth(font, count);
                    g.pose().pushPose();
                    g.pose().translate(0, 0, 200);
                    com.manta.api.text.MantaText.draw(g, font, count, tileX + 16 - tw, tileY + 8, 0xFFFFFFFF, true);
                    g.pose().popPose();
                }
            } else {
                String shortName = entry.getKey().contains(":")
                        ? entry.getKey().substring(entry.getKey().indexOf(':') + 1)
                        : entry.getKey();
                if (shortName.length() > 4) shortName = shortName.substring(0, 3) + "~";
                com.manta.api.text.MantaText.draw(g, font, shortName, tileX, tileY + 1, 0xFFAAAAAA, true);
            }
        }
    }

    /** 一覧の tooltip。dialog の上に出すので afterDialogRender (= screen 座標) で描く。 */
    @Override
    protected void afterDialogRender(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        if (blockGrid == null) return;
        if (fillerMode && !isRemovalMode()) return;

        List<Map.Entry<String, Integer>> entries = blockEntries();
        if (entries.isEmpty()) return;

        double lmx = toLocalMx(mouseX);
        double lmy = toLocalMy(mouseY);
        int idx = blockGrid.hitTest(lmx, lmy, blockScroll.offset(), entries.size());
        if (idx < 0) return;
        // R4.21.2: hitTest は viewport 下端を bound しないので、描画と同じ cull を掛ける。
        int tileY = blockGrid.tileY(idx, blockScroll.offset());
        if (tileY < blockGridY || tileY + CELL > blockGridY + GRID_ROWS * CELL) return;

        Map.Entry<String, Integer> entry = entries.get(idx);
        ItemStack stack = itemFromRegistryName(entry.getKey());
        List<Component> tooltip = new ArrayList<>();
        tooltip.add(stack.isEmpty()
                ? Component.literal(entry.getKey()).withStyle(net.minecraft.ChatFormatting.YELLOW)
                : stack.getHoverName());
        tooltip.add(Component.literal(entry.getValue() + "x")
                .withStyle(net.minecraft.ChatFormatting.GRAY));
        if (!stack.isEmpty() && useEmc && ProjectEBridge.hasEmcValue(stack)) {
            tooltip.add(Component.translatable(isRemovalMode()
                            ? "gui.advancedschematicannon.emc_converted"
                            : "gui.advancedschematicannon.emc_placed")
                    .withStyle(net.minecraft.ChatFormatting.LIGHT_PURPLE));
        }
        com.manta.api.render.ItemDraw.tooltip(g, font, tooltip, mouseX, mouseY);
    }

    // ================================================================= overlay (info)

    @Override
    protected String overlayJson() {
        if (optionStrip.isOpen()) {
            return loadModResourceJson(AdvancedSchematicCannon.MOD_ID, OPTIONS_LAYOUT);
        }
        return null;
    }

    @Override
    protected boolean closeOpenOverlay() {
        return optionStrip.close();
    }

    /**
     * Puts the screen in a named state for BelugaAOS's UI sweep ({@link AscScreenCatalogue}) and the wiki
     * ({@link AscWikiLive}): "options" opens the option strip, "main" and "storage" leave it closed; "filler" is the
     * wiki's stand-in switched to the filler mode (nothing on a screen the player opened). The sweep's four storage
     * states put the catalogue's cannon in the storage value they name, so every label {@link #storageKey} answers is
     * measured against its box, not only the one a new cannon starts with.
     */
    void wikiApplyState(String state) {
        optionStrip.setOpen("options".equals(state));
        if ("filler".equals(state) && wikiMode) {
            // A schematic leaving the slot clears the list (the cannon's tick): the filler mode starts with none.
            setFillerMode(true);
            wikiAction(menu.getBlockEntity(), "STOP");
        }
        switch (state) {
            case "storage-ae-only" -> cannonIn(false, StorageMode.AE_ONLY);
            case "storage-chest-only" -> cannonIn(false, StorageMode.CHEST_ONLY);
            case "remove-into-ae" -> cannonIn(true, StorageMode.AE_ONLY);
            case "remove-into-chest" -> cannonIn(true, StorageMode.CHEST_ONLY);
            case "block-list-long" -> blockListLong();
            default -> { }
        }
    }

    /**
     * The sweep's "block-list-long": the catalogue's cannon listing twice the blocks the grid shows, so the list's
     * scrollbar thumb is up to be dragged (BelugaAOS v57 drags every thumb it can see; an empty list hides its thumb).
     */
    private void blockListLong() {
        EMCSchematicCannonBlockEntity be = menu.getBlockEntity();
        if (be == null) return;
        be.sweepLongList(2 * GRID_COLS * GRID_ROWS);
        pushAll();
    }

    /**
     * The catalogue's cannon - a block entity of this client only - set to {@code storage} in the schematic mode, or in
     * the filler mode's remove module, then read back the way a tick reads a cannon's settings: without AE2 an AE value
     * shows the chest label, as it does to a player.
     */
    private void cannonIn(boolean remove, StorageMode storage) {
        EMCSchematicCannonBlockEntity be = menu.getBlockEntity();
        if (be == null) return;
        be.setFillerMode(remove);
        if (remove) be.setFillerModule(FillerModule.REMOVE);
        be.setStorageMode(storage);
        syncCooldown = 0;
        tickSettings();
        pushAll();
    }

    // ================================================================= the wiki's stand-in (改善1, 2026-10-07)

    /**
     * The wiki's stand-in: on its own cannon ({@link #wikiCreate}) the play, pause and stop, the settings and the owner's
     * toggle act on that cannon instead of sending ({@link #sendAllSettings}, {@link #onPlayPressed}), it places blocks
     * while it runs ({@link #wikiFrame}), and its slots are the wiki's to click. False for a screen the player opened.
     */
    private boolean wikiMode = false;
    /** The stand-in's last frame, and the blocks placed short of a whole one since. */
    private long wikiFrameAt = 0L;
    private double wikiCarry = 0;

    /**
     * The wiki's stand-in (改善1: every Manta UI screen operated in the wiki): a cannon of its own, in no level - its
     * block entity's writes and sync need one, so nothing it does reaches the world - with a schematic's block list, energy
     * and the player as its owner ({@code EMCSchematicCannonBlockEntity.wikiDemo}), over a throwaway inventory holding a
     * stack of stone and a range board for the filler mode's slots. Null without a player.
     */
    public static EMCSchematicCannonScreenV2 wikiCreate() {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (mc.player == null) return null;
        net.minecraft.world.level.block.Block block =
                com.example.advancedschematicannon.ModRegistry.EMC_CANNON_BLOCK != null
                        ? com.example.advancedschematicannon.ModRegistry.EMC_CANNON_BLOCK.get()
                        : com.example.advancedschematicannon.ModRegistry.ENHANCED_CANNON_BLOCK.get();
        EMCSchematicCannonBlockEntity be =
                new EMCSchematicCannonBlockEntity(mc.player.blockPosition(), block.defaultBlockState());
        be.wikiDemo(mc.player.getUUID());
        Inventory inv = new Inventory(mc.player);
        inv.setItem(0, new ItemStack(Items.STONE_BRICKS, 64));
        // A board with its range marked (an unmarked one makes a real cannon's filler start an error): 8 x 5 x 8 beside it.
        ItemStack board = new ItemStack(com.example.advancedschematicannon.ModRegistry.RANGE_BOARD_ITEM.get());
        net.minecraft.core.BlockPos at = mc.player.blockPosition();
        board.set(com.example.advancedschematicannon.item.ModDataComponents.RANGE_POS1.get(), at.offset(2, 0, 2));
        board.set(com.example.advancedschematicannon.item.ModDataComponents.RANGE_POS2.get(), at.offset(9, 4, 9));
        inv.setItem(1, board);
        EMCSchematicCannonScreenV2 s =
                new EMCSchematicCannonScreenV2(new EMCSchematicCannonMenu(0, inv, be), inv, be.getDisplayName());
        s.wikiMode = true;
        return s;
    }

    /** The stand-in's play, pause or stop on its own cannon; the next frame places from here. */
    private void wikiAction(EMCSchematicCannonBlockEntity be, String action) {
        be.wikiAction(action);
        wikiCarry = 0;
        pushAll();
    }

    /** The stand-in's menu is its own throwaway one: the wiki may click its slots. */
    @Override
    public boolean wikiLocalMenu() {
        return wikiMode;
    }

    /** The stand-in's settings, applied to its own cannon in the order {@code network.CannonData} applies them. */
    private void wikiApplySettings(EMCSchematicCannonBlockEntity be) {
        be.setPublicAccess(publicAccess);
        be.setReplaceMode(replaceMode);
        be.setStorageMode(storageMode);
        be.setSkipMissing(skipMissing);
        be.setSkipTileEntities(protectBlockEntities);
        be.setUseEmc(useEmc);
        be.setBlocksPerTick(blocksPerTick());
        be.setReuseSchematic(reuseSchematic);
        be.setFillerMode(fillerMode);
        be.setPreviewVisible(previewVisible);
        be.setFillerModule(fillerModule);
    }

    /**
     * Each frame of the stand-in (no tick reaches a wiki screen): while its cannon runs it places blocks at the cannon's
     * rate - its speed, per tick of 50 ms - and the page is pushed what moved.
     */
    private void wikiFrame() {
        long now = System.currentTimeMillis();
        EMCSchematicCannonBlockEntity be = menu.getBlockEntity();
        if (be != null && wikiFrameAt > 0L && be.getCannonState() == EMCSchematicCannonBlockEntity.State.RUNNING) {
            wikiCarry += Math.min(250L, now - wikiFrameAt) / 50.0 * blocksPerTick();
            int whole = (int) wikiCarry;
            wikiCarry -= whole;
            be.wikiPlace(whole);
        }
        wikiFrameAt = now;
        pushAll();
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        if (wikiMode) wikiFrame();
        super.render(g, mouseX, mouseY, partialTick);
    }

    private static final String OPTIONS_LAYOUT = "layouts/emc-schematic-cannon-options.json";

    // ================================================================= transport

    private boolean canPlay() {
        var s = menu.getCannonState();
        return s == EMCSchematicCannonBlockEntity.State.IDLE
                || s == EMCSchematicCannonBlockEntity.State.FINISHED
                || s == EMCSchematicCannonBlockEntity.State.ERROR
                || s == EMCSchematicCannonBlockEntity.State.PAUSED;
    }

    private boolean canPause() {
        return menu.getCannonState() == EMCSchematicCannonBlockEntity.State.RUNNING;
    }

    private boolean canStop() {
        var s = menu.getCannonState();
        return s == EMCSchematicCannonBlockEntity.State.RUNNING
                || s == EMCSchematicCannonBlockEntity.State.PAUSED;
    }

    private void onPlayPressed() {
        if (!canPlay()) return;
        EMCSchematicCannonBlockEntity be = menu.getBlockEntity();
        if (be == null) return;
        String action = switch (menu.getCannonState()) {
            case IDLE, FINISHED, ERROR -> "START";
            case PAUSED -> "RESUME";
            default -> null;
        };
        if (wikiMode) {
            if (action != null) wikiAction(be, action);
            return;
        }
        com.manta.api.data.Mirror data = data();
        if (action != null && data != null) {
            data.send("cannon-action", action);
        }
    }

    private void onPausePressed() {
        if (!canPause()) return;
        EMCSchematicCannonBlockEntity be = menu.getBlockEntity();
        if (be == null) return;
        if (wikiMode) {
            wikiAction(be, "PAUSE");
            return;
        }
        com.manta.api.data.Mirror data = data();
        if (data != null) {
            data.send("cannon-action", "PAUSE");
        }
    }

    private void onStopPressed() {
        if (!canStop()) return;
        EMCSchematicCannonBlockEntity be = menu.getBlockEntity();
        if (be == null) return;
        if (wikiMode) {
            wikiAction(be, "STOP");
            return;
        }
        com.manta.api.data.Mirror data = data();
        if (data != null) {
            data.send("cannon-action", "STOP");
        }
    }

    // ================================================================= server sync

    /**
     * The cannon's host on manta:data (MANTA_7_CONCEPT C4, network.CannonData): opened on the first action, closed
     * with the screen. The screen's values still come from the block entity's sync; only the input moved.
     */
    private com.manta.api.data.Mirror data;

    private com.manta.api.data.Mirror data() {
        if (data == null) {
            EMCSchematicCannonBlockEntity be = menu.getBlockEntity();
            if (be == null || be.getLevel() == null) return null;
            data = com.manta.api.data.Mirror.open(CannonData.channel(be.getLevel(), be.getBlockPos()),
                    CannonData.schema());
        }
        return data;
    }

    @Override
    public void removed() {
        super.removed();
        if (data != null) {
            data.close();
            data = null;
        }
    }

    private void sendAllSettings() {
        // 30 tick (1.5s): サーバー往復 + 反映時間を見込む。短すぎるとサーバー反映前に
        // containerTick が旧値で上書きし「動かしたつもりが戻る」UX バグが起きる (旧実装の実害)。
        syncCooldown = 30;
        EMCSchematicCannonBlockEntity be = menu.getBlockEntity();
        // The wiki's stand-in sends nothing: its own cannon takes the settings.
        if (wikiMode && be != null) wikiApplySettings(be);
        pushAll();
        if (wikiMode || be == null) return;
        com.manta.api.data.Mirror data = data();
        if (data == null) return;
        // The params of the layout's `cannon-settings` action, in its declaration order.
        data.send("cannon-settings", replaceMode.ordinal(), storageMode.ordinal(), skipMissing,
                protectBlockEntities, useEmc, blocksPerTick(), reuseSchematic, fillerMode, previewVisible,
                publicAccess, fillerModule.ordinal());
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        try {
            tickSettings();
        } finally {
            // Once per tick, whatever the sync did: the menu's own values (state, energy, progress)
            // move without a local change, and the pull re-read them on every frame.
            pushAll();
        }
    }

    private void tickSettings() {
        if (syncCooldown > 0) {
            syncCooldown--;
            return;
        }
        replaceMode = menu.getReplaceMode();
        skipMissing = menu.isSkipMissing();
        protectBlockEntities = menu.isSkipTileEntities();
        useEmc = menu.isUseEmc();
        reuseSchematic = menu.isReuseSchematic();
        previewVisible = menu.isPreviewVisible();
        fillerMode = menu.isFillerMode();
        fillerModule = menu.getFillerModule();
        publicAccess = menu.isPublicAccess();
        storageMode = ae2Available() ? menu.getStorageMode() : StorageMode.CHEST_ONLY;
        if (menu.getBlocksPerTick() > 0) {
            speedInput.setValue(menu.getBlocksPerTick());
        }
        // 撤去モードでは AE+チェストの同時指定が無い (搬入先は 1 つ) — 旧実装と同じ正規化。
        if (isRemovalMode() && storageMode == StorageMode.AE_AND_CHEST) {
            storageMode = ae2Available() ? StorageMode.AE_ONLY : StorageMode.CHEST_ONLY;
            sendAllSettings();
        }
        blockScroll.clamp();
    }

    // ================================================================= misc

    /**
     * Ctrl + 左クリックで EMC 燃料スロットへ搬入する経路 (旧実装から維持)。
     * button=2 の QUICK_MOVE として送り、Menu 側が燃料スロットへルーティングする。
     */
    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (menu.supportsEmc() && button == 0 && hasControlDown() && !hasShiftDown()
                && this.hoveredSlot != null && this.hoveredSlot.hasItem()) {
            this.slotClicked(this.hoveredSlot, this.hoveredSlot.index, 2,
                    net.minecraft.world.inventory.ClickType.QUICK_MOVE);
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    /**
     * JEI に避けさせる矩形。
     *
     * <p><b>leftPos/imageWidth ではなく視覚矩形を返す</b> — この基底は dialog を viewport 中心
     * pivot で auto-scale するため、scale != 1 のとき論理値 (leftPos, imageWidth) は
     * 画面上の見た目とずれる。旧実装は張り出しタブのために例外領域を返していたが、
     * MantaUI では dialog 1 枚なのでその矩形そのものを返す。
     */
    public List<Rect2i> getExclusionAreas() {
        float scale = dialogScale();
        int vw = Math.round(this.imageWidth * scale);
        int vh = Math.round(this.imageHeight * scale);
        int vx = Math.round(this.width / 2f - vw / 2f);
        int vy = Math.round(this.height / 2f - vh / 2f);
        return List.of(new Rect2i(vx, vy, vw, vh));
    }

    private java.util.UUID ownerUuid() {
        EMCSchematicCannonBlockEntity be = menu.getBlockEntity();
        return be == null ? null : be.getOwnerUUID();
    }

    /**
     * クライアント側の所有者判定。所有者・op・所有者の無い砲なら誰でも (server と同じ
     * {@link CannonOwnership#actsAsOwner} — op の権限レベルは server がクライアントへ送っている)。
     */
    private boolean isOwnerClient() {
        var mc = net.minecraft.client.Minecraft.getInstance();
        if (mc.player == null) return false;
        return CannonOwnership.actsAsOwner(ownerUuid(), mc.player.getUUID(), mc.player.hasPermissions(2));
    }

    private boolean isRemovalMode() {
        return fillerMode && fillerModule == FillerModule.REMOVE;
    }

    private boolean ae2Available() {
        EMCSchematicCannonBlockEntity be = menu.getBlockEntity();
        return be != null && be.isAe2Available();
    }

    private int blocksPerTick() {
        return Math.max(1, Math.min(256, Math.round(speedInput.value())));
    }

    private List<Map.Entry<String, Integer>> blockEntries() {
        EMCSchematicCannonBlockEntity be = menu.getBlockEntity();
        if (be == null) return List.of();
        LinkedHashMap<String, Integer> summary = be.getBlockSummary();
        return summary.isEmpty() ? List.of() : new ArrayList<>(summary.entrySet());
    }

    private int blockListContentHeight() {
        int count = blockEntries().size();
        if (count == 0) return 0;
        return ((count + GRID_COLS - 1) / GRID_COLS) * CELL;
    }

    /** The items whose name in the list says what they are made of (NeededItem.name). The list asks every frame. */
    private final Map<String, ItemStack> madeItems = new HashMap<>();

    private ItemStack itemFromRegistryName(String registryName) {
        if (registryName.contains("[")) return madeItems.computeIfAbsent(registryName, this::madeItem);
        try {
            ResourceLocation rl = ResourceLocation.parse(registryName);
            var blockOpt = BuiltInRegistries.BLOCK.getOptional(rl);
            if (blockOpt.isPresent()) {
                ItemStack stack = new ItemStack(blockOpt.get().asItem());
                if (!stack.isEmpty() && stack.getItem() != Items.AIR) return stack;
            }
            if (BuiltInRegistries.ITEM.containsKey(rl)) {
                var item = BuiltInRegistries.ITEM.get(rl);
                if (item != Items.AIR) return new ItemStack(item);
            }
        } catch (Exception ignored) {
        }
        return ItemStack.EMPTY;
    }

    private ItemStack madeItem(String name) {
        NeededItem item = NeededItem.named(name, minecraft.level.registryAccess());
        return item == null ? ItemStack.EMPTY : item.stack(1);
    }

    private static String formatCount(int count) {
        if (count >= 1000) return String.format("%.1fK", count / 1000.0);
        return String.valueOf(count);
    }

    private static String formatNumber(long num) {
        if (num >= 1_000_000_000) return String.format("%.1fB", num / 1_000_000_000.0);
        if (num >= 1_000_000) return String.format("%.1fM", num / 1_000_000.0);
        if (num >= 1_000) return String.format("%.1fK", num / 1_000.0);
        return String.valueOf(num);
    }
}
