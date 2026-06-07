package jp.exnakamura.maikurabuildtools;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

public class MaikuraBuildToolsModMenu implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return parent -> new BuildToolsConfigScreen(parent);
    }

    private static class BuildToolsConfigScreen extends Screen {
        private final Screen parent;

        protected BuildToolsConfigScreen(Screen parent) {
            super(Text.literal("Maikura Build Tools 設定"));
            this.parent = parent;
        }

        @Override
        protected void init() {
            int centerX = this.width / 2;
            int y = this.height / 2 - 50;

            addDrawableChild(ButtonWidget.builder(blockInfoText(), button -> {
                MaikuraBuildToolsMod.setBlockInfoDetailed(!MaikuraBuildToolsMod.isBlockInfoDetailed());
                button.setMessage(blockInfoText());
            }).dimensions(centerX - 120, y, 240, 20).build());

            addDrawableChild(ButtonWidget.builder(clearRadiusText(), button -> {
                int current = MaikuraBuildToolsMod.getClearLightRadius();
                int next = current < 16 ? 16 : current == 16 ? 32 : current == 32 ? 64 : current == 64 ? 128 : 16;
                MaikuraBuildToolsMod.setClearLightRadius(next);
                button.setMessage(clearRadiusText());
            }).dimensions(centerX - 120, y + 28, 240, 20).build());

            addDrawableChild(ButtonWidget.builder(Text.literal("完了"), button -> close())
                    .dimensions(centerX - 100, y + 70, 200, 20).build());
        }

        private Text blockInfoText() {
            return Text.literal("ブロック情報表示: " + (MaikuraBuildToolsMod.isBlockInfoDetailed() ? "詳細" : "簡易"));
        }

        private Text clearRadiusText() {
            return Text.literal("光源削除距離: " + MaikuraBuildToolsMod.getClearLightRadius());
        }

        @Override
        public void render(DrawContext context, int mouseX, int mouseY, float delta) {
            super.render(context, mouseX, mouseY, delta);
            context.drawCenteredTextWithShadow(this.textRenderer, this.title, this.width / 2, 24, 0xFFFFFF);
            context.drawCenteredTextWithShadow(this.textRenderer, Text.literal("設定は config/maikurabuildtools.properties に保存されます"), this.width / 2, 44, 0xA0A0A0);
        }

        @Override
        public void close() {
            this.client.setScreen(parent);
        }
    }
}
