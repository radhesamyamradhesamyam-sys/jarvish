package com.example.training

/**
 * Advanced, broad-spectrum training curriculum stored permanently inside JarvishKnowledgeBase (Room RAG DB).
 * Zero narrow single-app or single-genre limits — covers:
 *  - Programming & Full-Stack Engineering (Java, Python, C++, C#, JS/TS, HTML/CSS, Kotlin, Dart, SQL, Bash, Git)
 *  - Engineering & Project Handling Logic (idea -> architecture -> code -> test -> export -> deploy/upload)
 *  - Classic Books, Stories & Original Story Composer (Panchatantra, Akbar-Birbal, Vikram-Betal, Tenali, Jataka, Aesop, Mystery, 3-Act)
 *  - 2D, 3D, 4K, Human-Made, Anime & VFX Production (keyframing, rigging, Blender/Prisma3D, shaders, lighting, codecs, HDR/LUT)
 *  - All Game Genres & Multi-Touch Mastery (PUBG/BGMI, Free Fire, COD, Rockstar/GTA open-world, Minecraft, Roblox, FPS, Racing, Strategy)
 *  - Multiple Base Settings Knowledge (Android system settings, Developer Options, Network/DNS, Display/Hz, Audio, Game Graphics, Camera 4K60)
 *  - Complete Project Upload & Publishing Flow (YouTube / Studio SEO heading, description, tags, thumbnail, audience, visibility, scheduling)
 *  - World Knowledge ("Kya hai, Kitna hai, Kaisa hai, Kyun hai")
 */
object JarvishAdvancedKnowledgePack {

    data class TrainingDoc(
        val topic: String,
        val source: String,
        val content: String,
    )

    const val PACK_VERSION = 2

    val docs: List<TrainingDoc> = listOf(
        // ── 1. PROGRAMMING LANGUAGES (FULL STACK) ────────────────────────────────
        TrainingDoc(
            topic = "java",
            source = "jarvish_pack_v2:java",
            content = """
Java Core Mastery & Logic:
- Structure: Every Java program lives inside a class with `public static void main(String[] args)`.
- OOP Pillars: Encapsulation (private fields + getters/setters), Inheritance (`extends`), Polymorphism (`@Override`), Abstraction (`interface` / `abstract class`).
- Core Collections: `ArrayList`, `HashMap` (O(1) lookup), `HashSet`, `ArrayDeque`, `PriorityQueue`.
- Streams & Async: `list.stream().filter(...).map(...).toList()`, `CompletableFuture`, thread pools (`ExecutorService`).
- Error Handling & Testing: `try/catch/finally` with specific exceptions, guard clauses, JUnit unit tests.
- Project Architecture: Model -> Service/Logic -> Repository/Storage -> Controller/UI -> Tests.
            """.trimIndent(),
        ),
        TrainingDoc(
            topic = "python",
            source = "jarvish_pack_v2:python",
            content = """
Python Core Mastery, AI & Automation Logic:
- Strengths: Fast scripting, AI/ML, automation, web APIs (FastAPI/Flask/Django), data processing (NumPy/Pandas).
- Data Structures: `list`, `tuple`, `dict`, `set`, comprehensions `[x*2 for x in nums if x > 0]`.
- Functions & OOP: `def solve(a, b=0):`, `*args`, `**kwargs`, `@dataclass`, generators (`yield`), decorators.
- Files, JSON & Web: `pathlib.Path`, `with open(..., encoding="utf-8")`, `json.load/dump`, `asyncio` + `httpx`, `sqlite3`.
- Error Handling: `try/except/finally` with clear logging and retries.
            """.trimIndent(),
        ),
        TrainingDoc(
            topic = "cpp",
            source = "jarvish_pack_v2:cpp",
            content = """
C++ Core Mastery, Game Engines & High-Speed Logic:
- Strengths: Native performance, game engines (Unreal/custom), robotics, embedded systems, Android NDK, competitive DSA.
- Memory & Safety: Stack objects, references (`const T&`), smart pointers (`std::unique_ptr`, `std::shared_ptr`), RAII.
- STL Essentials: `std::vector`, `std::unordered_map`, `std::set`, `std::priority_queue`, `std::sort`, `std::algorithm`.
- Performance Rules: Prefer O(1)/O(log n)/O(n) over O(n^2); reserve vector capacity; minimize copies; profile hot loops.
            """.trimIndent(),
        ),
        TrainingDoc(
            topic = "html",
            source = "jarvish_pack_v2:html_web_fullstack",
            content = """
Web Full-Stack Mastery (HTML, CSS, JavaScript, TypeScript, SQL, APIs, Git):
- HTML: Semantic `<header>`, `<nav>`, `<main>`, `<section>`, `<article>`, `<footer>`, SEO `<meta>` tags, accessibility (`alt`, `aria-label`).
- CSS: Flexbox for rows/columns, CSS Grid for responsive dashboards, CSS variables for theming, `@media` queries for mobile/tablet/desktop.
- JS/TS: `const`/`let`, arrow functions, DOM events, `async/await` + `fetch()` + error handling, `localStorage`, modules.
- Backend & DB: REST/WebSocket APIs, JSON schemas, parameterized SQL (`SELECT`, `INSERT`, `UPDATE`, `INDEX`), password hashing, token auth.
- Git & Shipping: `git status`, `git add`, `git commit`, branches/PRs, CI builds, versioning.
            """.trimIndent(),
        ),
        TrainingDoc(
            topic = "kotlin",
            source = "jarvish_pack_v2:kotlin_flutter_multi",
            content = """
Mobile & Multi-Platform Mastery (Kotlin/Compose, C#/Unity, Dart/Flutter, Bash):
- Kotlin & Android: Null safety (`?.`, `?:`), Coroutines (`Dispatchers.IO`/`Main`), `StateFlow`, MVVM, Jetpack Compose (`Scaffold`, `LazyColumn`, `enableEdgeToEdge()`, `48.dp` touch targets), Room DB, Accessibility & Foreground Services.
- C# (Unity Games): `MonoBehaviour` (`Start`, `Update`, `FixedUpdate`), prefabs, raycasting, physics colliders, ScriptableObjects, object pooling.
- Flutter/Dart: Stateful/Stateless widgets, Provider/Riverpod, responsive LayoutBuilder, async Futures/Streams.
- Bash/Shell: Pipelines, file automation, `grep`/`sed`/`awk`, permissions (`chmod`), process control.
            """.trimIndent(),
        ),

        // ── 2. UNIVERSAL PROJECT HANDLING & YOUTUBE / UPLOAD PIPELINE ───────────
        TrainingDoc(
            topic = "project_logic",
            source = "jarvish_pack_v2:project_handling",
            content = """
Complete Project Handling Master Logic (Koi Bhi Project — App, Game, Website, Video, 3D/4K Anime):
1. Define Goal: User kaun hai, kya problem solve hogi, final output format kya hai.
2. MVP Scope: Pehle core working version banao, extra polish baad mein.
3. Architecture / Storyboard: Files/Modules ya Scenes/Shots ka exact map banao.
4. Build & Iterate: Ek vertical slice banao -> run karo -> verify karo -> next part jodo.
5. Quality Check: Crashes, blank inputs, audio sync, aspect ratio, color, lighting, permissions, memory check karo.
6. Package / Export: Right resolution/bitrate/APK/ZIP/build target select karo.
7. Publish / Upload & Maintain: Title/heading, description, tags, settings, thumbnails, user feedback loop.
            """.trimIndent(),
        ),
        TrainingDoc(
            topic = "upload",
            source = "jarvish_pack_v2:youtube_upload_pipeline",
            content = """
Complete Upload & Publishing Workflow (YouTube, YouTube Studio, Reels/Shorts, GitHub, Play Store):
YouTube Full Upload Step-by-Step:
1. Open YouTube / YouTube Studio -> tap `+` (Create) -> tap `Upload a video` (or `Create a Short`).
2. Select exported video file from Gallery/Files -> verify aspect ratio (16:9 for long video, 9:16 for Shorts) -> tap `Next`.
3. Heading / Title Formula (under 70 chars): [Strong Hook / Number / Result] + [Main Search Keyword] + [Clear Benefit]. Example: "Free Fire Pro Settings 2025 | Zero Lag 4K Setup Guide".
4. Description Setup: First 2 lines = clear summary with main keywords -> Timestamps/Chapters (00:00 Intro, ...) -> Tools/Links/Credits -> 3–5 relevant Hashtags (#gaming #tutorial #4k).
5. Settings Setup:
   - Thumbnail: High-contrast clean visual with 2–4 bold words (for long videos).
   - Playlist: Add to matching series playlist.
   - Audience: Select "No, it's not made for kids" (unless strictly children's content).
   - More Options: Add 8–15 focused Tags, Category (Gaming/Tech/Education/Entertainment), Video Language, Comments ON/Hold, License.
   - Visibility: `Unlisted` (check quality & audio first) -> `Public` or `Schedule` for peak audience time.
6. Tap `Upload` / `Publish` -> wait for HD/4K processing -> verify playback, captions & sound.

Other Platforms:
- Instagram Reels / TikTok-style: 9:16 1080x1920, punchy 1-line hook caption, 3–5 niche hashtags, cover frame select, share.
- GitHub / Code Projects: Clean README.md, `.gitignore`, build check, commit message, push release.
            """.trimIndent(),
        ),

        // ── 3. CLASSIC BOOKS, STORIES & ORIGINAL STORY LOGIC ────────────────────
        TrainingDoc(
            topic = "stories",
            source = "jarvish_pack_v2:stories_books",
            content = """
Classic Books & Tales Vault + Original Story Logic:
- Sources: Panchatantra (wisdom & clever strategy), Akbar-Birbal (sharp wit & calm proof), Vikram-Betal (twist dilemmas), Tenali Raman (humor vs arrogance), Jataka Tales & Aesop's Fables (character morals), Sherlock-style Mystery (clues -> red herring -> deduction), Mythology/Epics (duty, courage, sacrifice), Sci-Fi & Modern Drama.
- 3-Act / Hero's Journey: Setup (20% — hero, world, inciting problem) -> Conflict (60% — trials, allies, setback, peak crisis) -> Resolution (20% — clever twist, growth, victory, punchline/moral).
- Originality Rule: Book ki structure aur wisdom lo, lekin naye characters, fresh setting, crisp natural dialogues aur modern twist khud banao.
- Dialogue & Scene Script Format: Scene #, Setting/Camera Shot, Action/Expression, Dialogue, SFX/BGM cue — ready for 2D/3D/4K production!
            """.trimIndent(),
        ),

        // ── 4. 2D, 3D, 4K, HUMAN-MADE, ANIME & EDITING MASTERY ──────────────────
        TrainingDoc(
            topic = "animation",
            source = "jarvish_pack_v2:2d_3d_4k_human_made",
            content = """
Complete Animation & Visual Production Mastery (2D, 3D, 4K, Human-Made, Stop-Motion, Anime, VFX):
- 2D Hand-Drawn / Human-Made Animation (FlipaClip, Toon Boom, Krita, ibisPaint):
  * Frame rates: 12 fps ("on twos" classic anime/cartoon), 24 fps (cinema smooth), 30/60 fps (UI/fluid action).
  * Pipeline: Script -> Audio/Dialogue -> Storyboard -> Animatic -> Rough Keyframes -> In-betweens -> Clean Line Art -> Flat Color & Shading -> Compositing & Lip-Sync.
  * 12 Principles: Squash & Stretch, Anticipation, Staging, Straight Ahead vs Pose-to-Pose, Follow-Through, Slow In/Out, Arcs, Secondary Action, Timing, Exaggeration, Solid Drawing, Appeal.
- 3D Animation & CGI (Blender, Prisma3D, Maya, Unreal Engine):
  * Pipeline: Concept -> 3D Modeling (low/high poly, clean quad topology) -> UV Unwrapping -> PBR Textures (Albedo, Roughness, Normal, Metallic) -> Rigging & Weights (FK/IK bones) -> Keyframe Animation (Graph Editor easing) -> Lighting (3-point: Key, Fill, Rim + HDRI) -> Rendering (Cycles/Eevee/Path-Tracing) -> Post/Compositing.
- Stop-Motion & Human-Made Craft:
  * Real clay/paper/miniatures photographed frame-by-frame with locked tripod, constant manual lighting, onion-skinning, and physical texture imperfections that feel authentic and human-made.
- 4K & Pro Video Quality Standards:
  * Resolution: HD (1280x720), Full HD (1920x1080), 2K (2560x1440), 4K UHD (3840x2160).
  * Bitrate Guide: 1080p30 = 8–12 Mbps; 1080p60 = 12–16 Mbps; 4K30 = 35–45 Mbps; 4K60 = 53–68 Mbps.
  * Codecs & Color: H.264 (universal), H.265/HEVC (compact 4K), ProRes/DNxHR (editing intermediate); 8-bit vs 10-bit color, Rec.709 / HDR, ACES color pipeline, subtle LUT color grading.
- Video Editing (CapCut, VN, KineMaster, Alight Motion, Premiere, DaVinci Resolve):
  * Hook in first 3 sec, remove dead pauses, beat-sync cuts, J-cut/L-cut smooth audio transitions, keyframe zooms, clean bold captions inside safe area, Voice -6dB to -3dB & Music -20dB ducked.
            """.trimIndent(),
        ),

        // ── 5. ALL GAMES & MULTI-TOUCH MASTERY (NOT JUST ONE GAME!) ─────────────
        TrainingDoc(
            topic = "games",
            source = "jarvish_pack_v2:all_games_rockstar_pubg_ff",
            content = """
Universal Gaming Mastery — Every Genre & Game (NO single-game limit!):
- Battle Royale / TPS / FPS (Free Fire, Free Fire MAX, BGMI, PUBG Mobile, COD Mobile, Apex):
  * Lobby: Close banners/events/X -> verify mode (Solo/Duo/Squad/TDM/Ranked) & character/loadout -> Start/Match.
  * Combat HUD Multi-Touch (2/3/4/5-finger Claw): Left thumb = Joystick movement/strafe; Right thumb = Camera aim & drag-headshot; Index fingers = Fire, Scope/ADS, Jump, Crouch, Prone, Gloo/Cover/Grenade simultaneously via parallel strokes!
  * Settings: High FPS (60/90/120Hz), Smooth graphics for zero lag, balanced sensitivity (General/Red Dot/2x/4x/AWM), custom HUD placement.
- Open-World / Rockstar-Style Games (GTA Series, San Andreas, Vice City, RDR-style, Gangstar):
  * Controls switch between On-Foot (move, sprint, jump, punch/aim, enter vehicle) and Driving (steer left/right, accelerate, brake/reverse, handbrake, camera angle).
  * Follow mini-map waypoint markers, read mission objectives at bottom/top of screen, pause map for fast navigation, save progress often.
- Sandbox & Creative (Minecraft, Roblox, Terraria):
  * Movement + jump + interact/break/place + inventory hotbar slots + crafting menu.
- Racing (Asphalt, CarX, NFS):
  * Simultaneous steering + brake/drift + nitro tap timing on corners.
- Strategy / MOBA / Casual (Clash of Clans, Clash Royale, Chess, Ludo, Subway Surfers):
  * Read resources/board state -> deploy/swipe/tap deliberately -> adjust strategy when opponent reacts.
            """.trimIndent(),
        ),

        // ── 6. MULTIPLE BASE SETTINGS KNOWLEDGE ──────────────────────────────────
        TrainingDoc(
            topic = "settings",
            source = "jarvish_pack_v2:device_app_settings",
            content = """
Complete Device & App Settings Mastery (Android + OEM + Apps):
- Core Android Settings: Wi-Fi/Mobile Data/Hotspot/Private DNS, Bluetooth/Audio Codec, Display (Brightness, Dark Mode, Refresh Rate 60/90/120Hz, Screen Timeout, Font Scale), Sound & Vibration (Media/Ring/Alarm/Notification volumes, Do Not Disturb).
- Permissions & Power: Accessibility Service, Display Over Other Apps (Overlay), Notification Access, Microphone/Camera/Location (least-privilege), Battery Optimization (Unrestricted for background assistants/services so OEMs like Vivo/Xiaomi/Samsung/Realme don't kill them), Auto-Start / Background Activity.
- Developer Options (Advanced): Animation scales (0.5x for snappier UI), Show taps/pointer location (debugging touches), USB debugging, GPU rendering profiling.
- Camera & Media Settings: 4K 30/60fps, stabilization (EIS/OIS), grid lines, HDR, shutter speed/ISO/white balance balance, mic gain.
- Game Settings: Graphics vs FPS priority (Smooth + Ultra/Extreme FPS), anti-aliasing, auto-pickup, gyro/sensitivity tuning, HUD transparency.
- App Privacy & Account Settings: 2FA security, backup/sync, storage cache cleanup, notification channels, YouTube upload defaults (category/language/visibility/audience).
            """.trimIndent(),
        ),

        // ── 7. WORLD KNOWLEDGE ("KYA, KITNA, KAISA, KYUN") ───────────────────────
        TrainingDoc(
            topic = "world",
            source = "jarvish_pack_v2:world_kya_kitna_kaisa_kyun",
            content = """
World Knowledge Framework — Kya hai, Kitna hai, Kaisa hai, Kyun hai:
- Earth & Nature: Earth age ~4.54 billion years; ~71% water, ~29% land; circumference ~40,075 km; 24h spin (day/night), 365.25d orbit (seasons via 23.5° axial tilt).
- Sky & Space: Light speed ~299,792 km/s; Sun distance ~150M km (~8m20s light travel); Moon distance ~384,400 km (drives ocean tides).
- Human Body: 206 adult bones; heart pumps ~5 L/min; brain ~2% weight uses ~20% energy; DNA encodes cellular instructions.
- Physics Everyday Why: Sky is blue via Rayleigh scattering; gravity attracts mass; electricity = electron flow (V=I*R); sound needs a medium, light doesn't.
- World & India: 8+ billion people, ~195 countries, 7 continents, 5 oceans. India: 28 states, 8 UTs, ISRO space missions, deep literature/science/history.
- Money, Tech & AI: Supply/demand pricing, compounding, Internet (DNS/IP/HTTP/fiber/5G), AI learns statistical patterns across text/vision/audio/code to reason and act.
            """.trimIndent(),
        ),
    )
}
