**Test version.** Works in our automatic tests (Fabric 1.21.11, real client), but has not been played long enough to be called stable. Please report anything that looks wrong on Discord or as a GitHub issue.

### New in beta 7
- **Tidied up every menu**: text sits on the same line everywhere, titles, back button and search share one height, and pages fade out softly at the edges while you scroll.
- **Descriptions** may use two lines now instead of being cut off with dots. All texts are shorter and clearer.
- A mod that the server turned off says so on its card and page, and the server notice no longer covers the close button.
- Dark mode uses clean greys, the purple tint is gone.
- Notes are quiet lines, only real warnings keep a coloured bar.
- Buttons that lead to lumitier.dev only show when the site can be reached.
- This window is available in German too.

### New in beta 5 and 6
- The mod list only shows mods that are still being worked on.

### New in beta 4
- **New server notice**: when a server disables mods, one slim card lists them all instead of one card per mod. It follows your accent colour and light mode, and a thin bar shows how long it stays.
- Servers can say **why** a mod is off. The reason shows in the notice and on the mod's page (needs LumiLibControlPlugin 2.4.0-beta.2).
- Choose the **corner** for the notice in the LumiLib settings.
- The notice waits until the world has loaded and stays on top of other overlays.

### New in beta 3
- **New colour menu**: a big colour wheel, a brightness slider and an opacity slider where it matters, old and new colour side by side, suggestions and your recent colours in one tidy grid.
- **Pipette**: take any colour straight from the game. The menu steps aside and a magnifier shows the exact pixel under your mouse.
- Ctrl C copies the current colour, Ctrl V pastes a hex value.
- The colour menu stays where it opened and closes when you scroll. It used to drift along with the page.
- **Categories** are one calm bar now, exactly in line with the page tab above and the cards below.
- Text on light accent colours (yellow, mint) turns dark so you can read it.
- The accent colour sometimes got an opacity slider it doesn't need, and pure black turned blue. Fixed.

### New in beta 2
- **Choosing an item, enchantment or player** now looks like the rest of the menu. Items show their name while you point at them, lists show how far they go, and the enchantment level has minus, plus and an Apply button.
- **Light mode**: the colour picker and tooltips stayed dark with dark text on them. Fixed.
- **Scroll bar** on every page, you can also drag it.
- Descriptions that don't fit their row appear in full when you rest the mouse on them.
- Every mod has a short description in English and German that fits its card.
- Card borders were cut off on the right, divider lines had different thickness, and text sat a little too low next to icons. Fixed.
- One accent blue in dark and light mode.

### New LumiLib menu
- **Top bar** with the pages Mods, Favorites, Updates and Settings, a search field (Ctrl K), your account and a close button.
- **Sidebar with all your mods**, one click opens a mod's settings. Collapse it to icons with the button top left; hovering an icon shows the name. LumiLib remembers whether it was open.
- Every mod is a **card**: icon, name, one line of description, version, category and whether it is linked to LumiLib.
- **Favorites**: click the heart on a card. The Favorites page lists only those.
- **Categories** above the cards (All, Library, Visuals, Utility, Server, Other; empty ones are hidden) and **sorting** on the right: Recommended, Name A to Z, Name Z to A.
- **Status line** at the bottom: account, Minecraft version, how many mods are linked, and a link to lumitier.dev.
- Settings and update pages use the same look and are drawn a size larger, so they match the cards.
- **Light mode** for the whole menu (Settings, Appearance, Dark Theme off).
- **New colour picker**: Apply and Cancel (Escape cancels, Enter applies). Used for the accent colour and every colour option in mods built on LumiLib.
- **Font choice**: Poppins, Inter or Nunito. All three are under the SIL Open Font License and may be shipped with the mod.
- **Settings button** (gear) in the top bar opens the LumiLib settings directly.
- Cleaner setting cards: more room, inset dividers, the same card look as the overview.
- **Search finds settings**: Ctrl K now also lists matching options of every mod; a click jumps to the option and highlights it.
- **Share settings**: export all LumiLib settings as a code to the clipboard, import a friend's code (Settings, Sharing & server profiles).
- **Server profiles**: save your settings for the server you are on; they are loaded when you join it and your normal settings come back when you leave.
- **History**: the History page lists every change of this session with Undo.
- **What's new** window after an update (also under "What's new" in the sidebar).
- **Keyboard**: arrow keys pick a card, Enter opens it, arrow down leaves the search field. Every installed Lumitier mod has its own key under Controls that opens its settings directly (unbound by default).
- **Updates page connected to lumitier.dev**: available updates, new Lumitier mods you don't have yet, and the changelogs of every mod to expand. Only one file is downloaded, nothing is sent; can be turned off in the settings.
- Sharper text: LumiLib now renders its menu at whole-pixel sizes. Poppins throughout.
- Choice fields are wider and step back when you click the left arrow.
- The menu fonts now include typographic quotes, bullets, degree, euro and common accented letters.
- Fixes: buttons, tooltips and the colour picker measure text in the font they draw it with; pasted share codes are size-limited.

Works with all current Lumitier mods (2.0.0 and newer). Fabric 1.21.11 only for now; the NeoForge and other Minecraft versions keep LumiLib 2.3.0 until the next port.
