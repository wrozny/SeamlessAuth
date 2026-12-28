package seamlessauth.client;

import java.io.IOException;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineLabel;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.fml.ModLoadingContext;
import org.jetbrains.annotations.Nullable;
import seamlessauth.SeamlessAuth;
import seamlessauth.core.CredentialStore;

/** Lists the saved passwords. A password is hidden until the player asks to see it, in case someone is watching. */
public final class PasswordsScreen extends Screen {
    private static final int WHITE = 0xFFFFFF;
    private static final int GRAY = 0xA0A0A0;
    private static final int BUTTON_WIDTH = 74;

    @Nullable private final Screen parent;
    private PasswordList list;
    private Button showButton;
    private Button copyButton;
    private Button changeButton;
    private MultiLineLabel notice = MultiLineLabel.EMPTY;
    private boolean revealed;

    public PasswordsScreen(@Nullable Screen parent) {
        super(ClientAuth.text("passwords.title"));
        this.parent = parent;
    }

    /** The "Config" button in the mod list. */
    public static void registerAsConfigScreen() {
        ModLoadingContext.get().registerExtensionPoint(ConfigScreenHandler.ConfigScreenFactory.class,
                () -> new ConfigScreenHandler.ConfigScreenFactory((minecraft, parent) -> new PasswordsScreen(parent)));
    }

    @Override
    protected void init() {
        revealed = false;
        list = new PasswordList();
        notice = MultiLineLabel.EMPTY;
        try {
            List<CredentialStore.Saved> saved = ClientAuth.savedPasswords();
            saved.forEach(password -> list.add(new PasswordEntry(password)));
            if (saved.isEmpty()) {
                notice = MultiLineLabel.create(font, ClientAuth.text("passwords.empty"), width - 40);
            }
        } catch (IOException e) {
            SeamlessAuth.LOGGER.error("Cannot read saved passwords", e);
            notice = MultiLineLabel.create(font,
                    ClientAuth.text("store_unreadable", ClientAuth.credentialsFile().toString()), width - 40);
        }
        addRenderableWidget(list);

        int left = width / 2 - (4 * BUTTON_WIDTH + 12) / 2;
        int y = height - 28;
        showButton = addRenderableWidget(Button.builder(ClientAuth.text("passwords.show"), button -> {
            revealed = !revealed;
            updateButtons();
        }).bounds(left, y, BUTTON_WIDTH, 20).build());
        copyButton = addRenderableWidget(Button.builder(ClientAuth.text("passwords.copy"), button -> {
            minecraft.keyboardHandler.setClipboard(list.getSelected().saved.password());
            button.setMessage(ClientAuth.text("passwords.copied"));
        }).bounds(left + BUTTON_WIDTH + 4, y, BUTTON_WIDTH, 20).build());
        changeButton = addRenderableWidget(Button.builder(ClientAuth.text("passwords.change"),
                button -> minecraft.setScreen(new ChangePasswordScreen(this)))
                .bounds(left + 2 * (BUTTON_WIDTH + 4), y, BUTTON_WIDTH, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> onClose())
                .bounds(left + 3 * (BUTTON_WIDTH + 4), y, BUTTON_WIDTH, 20).build());

        // The password of the server being played on is the one most likely wanted, and the only one that can be changed.
        list.children().stream().filter(entry -> ClientAuth.canChange(entry.saved)).findFirst()
                .or(() -> list.children().stream().findFirst()).ifPresent(list::setSelected);
        updateButtons();
    }

    private void updateButtons() {
        PasswordEntry selected = list.getSelected();
        showButton.active = selected != null;
        showButton.setMessage(ClientAuth.text(revealed ? "passwords.hide" : "passwords.show"));
        copyButton.active = selected != null;
        copyButton.setMessage(ClientAuth.text("passwords.copy"));
        changeButton.active = selected != null && ClientAuth.canChange(selected.saved);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, title, width / 2, 12, WHITE);
        notice.renderCentered(graphics, width / 2, height / 2 - 20);
        if (list.getSelected() != null && !changeButton.active) {
            graphics.drawCenteredString(font, ClientAuth.text("passwords.change_hint"), width / 2, height - 42, GRAY);
        }
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    private final class PasswordList extends ObjectSelectionList<PasswordEntry> {
        PasswordList() {
            super(PasswordsScreen.this.minecraft, PasswordsScreen.this.width, PasswordsScreen.this.height,
                    32, PasswordsScreen.this.height - 48, 28);
        }

        void add(PasswordEntry entry) {
            addEntry(entry);
        }

        @Override
        public void setSelected(@Nullable PasswordEntry entry) {
            if (entry != getSelected()) {
                revealed = false;
            }
            super.setSelected(entry);
            updateButtons();
        }

        @Override
        public int getRowWidth() {
            return Math.min(320, width - 30);
        }

        @Override
        protected int getScrollbarPosition() {
            return width / 2 + getRowWidth() / 2 + 6;
        }
    }

    private final class PasswordEntry extends ObjectSelectionList.Entry<PasswordEntry> {
        private final CredentialStore.Saved saved;
        private final Component label;

        PasswordEntry(CredentialStore.Saved saved) {
            this.saved = saved;
            Component address = saved.addresses().isEmpty()
                    ? ClientAuth.text("passwords.unknown_address") : Component.literal(String.join(", ", saved.addresses()));
            this.label = ClientAuth.text("passwords.account", address, saved.playerName());
        }

        @Override
        public void render(GuiGraphics graphics, int index, int top, int left, int width, int height,
                           int mouseX, int mouseY, boolean hovered, float partialTick) {
            boolean visible = revealed && list.getSelected() == this;
            // A fixed number of stars does not reveal the length.
            String password = visible ? saved.password() : "************";
            graphics.drawString(font, font.plainSubstrByWidth(label.getString(), width - 8), left + 3, top + 2, WHITE);
            graphics.drawString(font, font.plainSubstrByWidth(password, width - 8), left + 3, top + 13,
                    visible ? WHITE : GRAY);
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            list.setSelected(this);
            return true;
        }

        @Override
        public Component getNarration() {
            return label;
        }
    }
}
