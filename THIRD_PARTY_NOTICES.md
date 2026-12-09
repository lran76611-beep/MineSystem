# License & Third-Party Notices / 许可边界与第三方开源声明

## 1. MineSystem Project Licensing / 本项目许可说明

MineSystem uses a split license so code can be freely reused while bundled artwork and narrative writing retain attribution:

- **Source Code** (`src/main/java/**`, `src/test/java/**`, `build-tools/**`, and the bundled `dsh-minesystem` plugin): **MIT License** — see [`LICENSE`](LICENSE).
- **Bundled Art, Portraits, Animations & Narrative Copy** (`src/main/resources/**`, `docs/assets/**`): **Creative Commons Attribution 4.0 International (CC-BY-4.0)** — https://creativecommons.org/licenses/by/4.0/legalcode.
- **Customization Documentation** (`docs/customization/**`, `README.md`): **MIT License / CC-BY-4.0** (free to copy, adapt, and feed into AI Agents with attribution).

---

## 2. Third-Party Open-Source Projects & Integrations / 第三方开源项目与联动致谢

MineSystem builds upon and integrates with the following projects. Copyright and licensing remain with their respective authors:

| Project | Author / Organization | License | Relationship to MineSystem |
| :--- | :--- | :--- | :--- |
| **[ApricityUI (晴雪UI)](https://www.curseforge.com/minecraft/mc-mods/apricityui)** ([Modrinth](https://modrinth.com/mod/apricityui)) | MerrySnow / Tower of Sighs | **LGPL-2.1** | Required external runtime dependency (`>= 1.3.2` on Client & Server); **not bundled** inside the MineSystem JAR. Powers all HTML/CSS/JS screens and HUD overlays. |
| **[MinecraftForge](https://github.com/MinecraftForge/MinecraftForge)** & **ForgeGradle** | MinecraftForge Team | **LGPL-2.1** | Mod loader runtime and Gradle build toolchain for Minecraft `1.20.1`. |
| **[JLayer](https://github.com/umjammer/jlayer)** (`com.googlecode.soundlibs:jlayer:1.0.1.4`) | JavaZoom / SoundLibs | **LGPL-2.1** | Pure-Java MP3 decoder for TTS voice playback. Bundled and privately relocated inside the mod JAR (original manifest preserved at `META-INF/licenses/jlayer/MANIFEST.MF`). |
| **[JCodec](https://github.com/jcodec/jcodec)** (`org.jcodec:jcodec:0.2.5`, `jcodec-javase:0.2.5`) | JCodec Contributors | **BSD-2-Clause** | Pure-Java H.264/MP4 frame decoder for animated persona portraits. Bundled inside the mod JAR. |
| **[Just Enough Items (JEI)](https://github.com/mezz/JustEnoughItems)** | mezz | **MIT** | Optional client integration (`compileOnly` via BlameJared Maven; **not bundled**). Enables accurate modded machine & crafting recipe lookup. |
| **[FTB Quests](https://github.com/FTBTeam/FTB-Quests)**, **[FTB Teams](https://github.com/FTBTeam/FTB-Teams)**, **[FTB Library](https://github.com/FTBTeam/FTB-Library)** | Feed The Beast Ltd | **All Rights Reserved** | Optional integration (`compileOnly` resolved directly from FTB's official Maven; **never bundled or redistributed** in this repository or JAR). Enables modpack quest import and team progress sync. |
| **[DeepSeek Harness (DSH)](https://github.com/deepseek-ai)** & **Cordis** / **Model Context Protocol (MCP)** | DeepSeek / Cordis / MCP Community | **MIT** | Optional local bridge & MCP interoperability via the bundled `dsh-minesystem` (`v0.2.0`) plugin. |
| **[OW2 ASM](https://asm.ow2.io/)** (`org.ow2.asm:asm:9.7.1`) | OW2 Consortium | **BSD-3-Clause** | Build-time only (`build-tools/RelocateJLayer.groovy`); never shipped in the mod JAR. |
| **[JUnit 5](https://junit.org/junit5/)** (`org.junit.jupiter:junit-jupiter:5.10.2`) | JUnit Team | **EPL-2.0** | Automated test suite only (`testImplementation`); never shipped in the mod JAR. |

---

## 3. LGPL-2.1 Notice for Privately Relocated JLayer

MineSystem privately relocates JLayer `1.0.1.4` (`LGPL-2.1`) into an internal package during `gradle build` (`build-tools/RelocateJLayer.groovy`) strictly to prevent classpath/module collisions with other Minecraft mods. Because MineSystem itself is published under the MIT License with full Gradle build scripts, anyone can modify, upgrade, or replace JLayer and rebuild the mod JAR from source via `./gradlew build`.
