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

    const val PACK_VERSION = 4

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

        TrainingDoc(
            topic = "stories",
            source = "jarvish_pack_v3:raghav_madhav_mastery_story",
            content = """
कहानी (ज्ञान / सीख): दस मिनट का जादू — राघव और चित्रकार माधव जी (Keywords: raghav, madhav, kahani, story, shortcut, mehnat, abhyas, dhairya, patience, practice, mastery, painting, seekh, सीख)

एक छोटे से शहर में राघव नाम का एक लड़का रहता था। उसे हमेशा लगता था कि जो लोग बड़े काम करते हैं, उनके पास शायद कोई जादू की छड़ी होती है। एक दिन वह शहर के सबसे मशहूर चित्रकार माधव जी के पास गया। माधव जी की बनाई एक पेंटिंग की प्रदर्शनी में लोगों की भीड़ लगी थी। राघव ने उनसे पूछा, "सर, मैंने सुना है आपकी एक तस्वीर लाखों में बिकती है। क्या आप मुझे भी कोई ऐसा तरीका सिखा सकते हैं कि मैं कम वक्त में बड़ा काम कर लूँ?"

माधव जी मुस्कुराए और बोले, "तरीका तो बहुत सीधा है, पर क्या तुम उसकी कीमत चुकाने को तैयार हो?"
राघव ने झट से कहा, "हाँ, बिल्कुल!"

माधव जी ने एक छोटा-सा कैनवास उठाया, ब्रश डुबोया और सिर्फ़ दस मिनट में पहाड़, बादल और एक चमकते सूरज का ऐसा खाका खींच दिया जो देखते ही ज़िंदा लगने लगा। उन्होंने कैनवास राघव की तरफ बढ़ाया और कहा, "यह लो। इसे बाज़ार में दिखाना, तुम्हें इसकी असली कीमत समझ आ जाएगी।"

राघव को लगा कि माधव जी मज़ाक कर रहे हैं। दस मिनट में खींची लकीरों का भला क्या दाम होगा? फिर भी वह कैनवास लेकर बाज़ार गया। वहाँ एक कला पारखी ने उसे देखा, परखा और तुरंत खरीदने की बात करने लगा। राघव हैरान रह गया।

अगले दिन राघव दौड़ा-दौड़ा माधव जी के पास लौटा। "सर, यह कमाल कैसे हुआ? मुझे भी सिखाइए कि दस मिनट में ऐसा जादू कैसे करते हैं।"

माधव जी ने खिड़की के बाहर देखा और बोले, "बेटा, यह दस मिनट का जादू नहीं है। इस एक तस्वीर को दस मिनट में बनाने की काबिलियत पाने में मुझे तीस साल लगे हैं। मैंने सालों तक धूप-छांव देखी, गलतियाँ कीं, रंग खराब किए और हर दिन अभ्यास किया। तब जाकर हाथ इतने सधे कि कम वक्त में गहराई उतर आए।"

राघव को अपनी गलती समझ आ गई। वह शॉर्टकट ढूँढ रहा था, जबकि असली चीज़ थी लगातार मेहनत और धैर्य।

कहानी की सीख:
• शॉर्टकट टिकाऊ नहीं होता: तेज़ नतीजे अक्सर सालों की शांत मेहनत के बाद ही दिखते हैं।
• वक्त की कद्र: हर दिन का थोड़ा-थोड़ा अभ्यास आगे चलकर बड़ा फ़र्क डालता है।
            """.trimIndent(),
        ),

        TrainingDoc(
            topic = "stories",
            source = "jarvish_pack_v4:babuji_purani_cycle_2d_script",
            content = """
कहानी का शीर्षक: बाबूजी की पुरानी साइकिल (Human-Made 2D स्क्रिप्ट) (Keywords: babuji, purani cycle, saikil, rohan, बाबूजी, पुरानी साइकिल, रोहन, बारिश, बाइक, 2d script, स्क्रिप्ट, kahani, story, सीख)

सीन 1: सुबह की खट-खट (घर का आँगन)
विज़ुअल: एक छोटे कस्बे का पुराना घर। सुबह की धूप आँगन में पड़ रही है। बाबूजी (उम्र 60, सफ़ेद कुर्ता-पायजामा, चश्मा) अपनी पुरानी काली साइकिल की चेन में तेल डाल रहे हैं। पास में बेटा रोहन (उम्र 25, पैंट-शर्ट, ऑफिस बैग) खड़ा है।
रोहन (चिढ़कर): "पापा, इस खटारा साइकिल को अब कबाड़ में दे दीजिए। मैं नई बाइक ले आया हूँ, फिर भी आप इसी पर सब्ज़ी लेने जाते हैं। मोहल्ले में मेरी इज़्ज़त का सवाल है!"
बाबूजी (मुस्कुराकर): "बेटा, यह सिर्फ़ लोहा नहीं है। इसी पर बिठाकर तुझे स्कूल छोड़ा था, और तेरी माँ के साथ पहली बार मेला देखने गया था।"

सीन 2: बारिश की शाम और बाइक का बंद होना
विज़ुअल: शाम को तेज़ बारिश हो रही है। सड़क पर पानी भरा है। रोहन की नई बाइक बीच रास्ते में बंद हो गई है। वह भीगता हुआ किक मार रहा है, पर बाइक स्टार्ट नहीं हो रही।
वॉइसओवर (Narrator): "उस शाम तेज़ बारिश ने शहर की रफ़्तार रोक दी। रोहन की चमकती नई बाइक पानी में जवाब दे गई।"

सीन 3: पुरानी साइकिल का सहारा
विज़ुअल: दूर से साइकिल की घंटी बजती है—'ट्रिन-ट्रिन'। बाबूजी रेनकोट पहने अपनी उसी पुरानी साइकिल पर आते दिखते हैं और रोहन के पास रुकते हैं।
बाबूजी: "आ बैठ पीछे, वरना भीगकर बुखार आ जाएगा।"
विज़ुअल: रोहन की आँखों में नमी आ जाती है। वह चुपचाप पीछे बैठ जाता है और बाबूजी पानी चीरते हुए साइकिल आगे बढ़ाते हैं।

सीन 4: घर की दहलीज़ (सीख)
विज़ुअल: दोनों घर पहुँचते हैं। रोहन तौलिए से सिर पोंछते हुए साइकिल को प्यार से छूता है।
रोहन: "माफ़ करना पापा, मैं नई चमक में पुराने साथ की कीमत भूल गया था।"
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

        TrainingDoc(
            topic = "animation",
            source = "jarvish_pack_v4:2d_skill_apps_settings_guide",
            content = """
2D स्किल ऐप्स और सेटिंग्स गाइड (Mobile & Windows) (Keywords: 2d, animation, tweencraft, flipaclip, opentoonz, krita, vn editor, capcut, onion skin, keyframes, lip-sync, bone rigging, plastic tool, export, settings, सेटिंग्स, 1080p, 12 fps, 24 fps, 30 fps)

1. मोबाइल पर TweenCraft ऐप (आसान 2D कार्टून और लिप-सिंक):
- प्रोजेक्ट रेशियो: 16:9 (YouTube Landscape) चुनें।
- कैरेक्टर व बैकग्राउंड: Background से घर/बारिश का सीन लें, Character से बाबूजी और रोहन चुनें।
- एनिमेशन (Keyframes): कैरेक्टर के नीले जॉइंट्स (Joints) से हाथ-पैर हिलाएँ और नीचे '+' (Next Frame) दबाएँ।
- आवाज़ (Lip-Sync): कैरेक्टर के ऊपर Mic आइकन दबाकर खुद संवाद बोलें, होंठ अपने आप हिलेंगे।
- एक्सपोर्ट सेटिंग: ऊपर दाईं तरफ Export -> 1080p Full HD चुनें।

2. मोबाइल पर FlipaClip ऐप (खुद ड्रॉइंग करके 2D एनिमेशन):
- कैनवास साइज: YouTube 1080p (1920x1080) चुनें।
- FPS (स्पीड): 12 FPS पर सेट करें (1 सेकंड में 12 चित्र)।
- ज़रूरी सेटिंग: ऊपर Three Dots -> 'Onion Skin' ऑन करें (पिछला चित्र हल्का देखने के लिए)।
- लेयर्स: Layer 1 पर बैकग्राउंड और Layer 2 पर कैरेक्टर बनाएँ।

3. विंडोज़ PC पर OpenToonz या Krita (फ्री प्रोफेशनल सॉफ्टवेयर):
- New Scene सेटिंग: Resolution 1920x1080 और Frame Rate 24 fps रखें।
- बोन रिगिंग: हाथ-पैर आसानी से हिलाने के लिए 'Plastic Tool / Bone Rigging' का उपयोग करें।

4. फाइनल वीडियो एडिटिंग (VN Editor / CapCut):
- स्क्रीन साइज: 16:9 चुनें।
- ऑडियो बैलेंस: मुख्य आवाज़ 100% और बारिश/घंटी के साउंड इफ़ेक्ट्स 15% पर रखें।
- फाइनल एक्सपोर्ट: 1080p, 30fps, MP4 में सेव करें।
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
