package seamlessauth.client;

import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineLabel;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import seamlessauth.core.Passwords;

/** Changes the password on the server being played on. The text is visible, so there is no need to type it twice. */
final class ChangePasswordScreen extends Screen {
    private final Screen parent;
    private EditBox input;
    private Button saveButton;
    private Button generateButton;
    private Component message = Component.empty();
    private boolean waiting;

    ChangePasswordScreen(Screen parent) {
        super(ClientAuth.text("change.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        // init() also runs when the window is resized, so keep what was typed.
        String typed = input == null ? "" : input.getValue();
        int left = width / 2 - 150;
        int y = height / 2 - 30;
        input = new EditBox(font, left, y, 300, 20, ClientAuth.text("change.new_password"));
        input.setMaxLength(Passwords.MAX_LENGTH);
        input.setFilter(text -> text.isEmpty() || Passwords.isWellFormed(text));
        input.setResponder(text -> {
            message = Component.empty();
            updateButtons();
        });
        addRenderableWidget(input);
        generateButton = addRenderableWidget(Button.builder(ClientAuth.text("change.generate"),
                button -> input.setValue(Passwords.generate())).bounds(left, y + 26, 98, 20).build());
        saveButton = addRenderableWidget(Button.builder(ClientAuth.text("change.save"), button -> save())
                .bounds(left + 101, y + 26, 98, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> onClose())
                .bounds(left + 202, y + 26, 98, 20).build());
        input.setValue(typed);
        setInitialFocus(input);
        updateButtons();
    }

    private void updateButtons() {
        if (saveButton != null) {
            saveButton.active = !waiting && !input.getValue().isEmpty();
            generateButton.active = !waiting;
            input.setEditable(!waiting);
        }
    }

    private void save() {
        Optional<Component> error = ClientAuth.changePassword(input.getValue(), this::onResult);
        waiting = error.isEmpty();
        message = error.<Component>map(text -> text.copy().withStyle(ChatFormatting.RED))
                .orElseGet(() -> ClientAuth.text("change.sending"));
        updateButtons();
    }

    private void onResult(boolean changed, Component result) {
        waiting = false;
        message = result;
        updateButtons();
        // The player may have left this screen in the meantime.
        if (changed && minecraft.screen == this) {
            onClose();
        }
    }

    @Override
    public void tick() {
        input.tick();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, title, width / 2, 12, 0xFFFFFF);
        graphics.drawString(font, input.getMessage(), input.getX(), input.getY() - 12, 0xA0A0A0);
        MultiLineLabel.create(font, message, 300).renderCentered(graphics, width / 2, input.getY() + 56);
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }
}
