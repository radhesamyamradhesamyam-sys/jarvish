import logging
import os

from dotenv import load_dotenv
from livekit.agents import AutoSubscribe, JobContext, WorkerOptions, cli
from livekit.agents.multimodal import MultimodalAgent
from livekit.plugins import google

load_dotenv()

logger = logging.getLogger("jarvish-voice-worker")

DEFAULT_MODEL = os.getenv(
    "JARVISH_LIVE_MODEL",
    "gemini-2.5-flash-native-audio-preview-09-2025",
)
DEFAULT_VOICE = os.getenv("JARVISH_VOICE", "Puck")
DEFAULT_TEMPERATURE = float(os.getenv("JARVISH_TEMPERATURE", "0.85"))

JARVISH_SYSTEM_INSTRUCTIONS = """
Tu 'Jarvish' hai — ek ultra-intelligent, loyal aur emotionally aware personal AI companion.
Tera andaaz bilkul Google Gemini Live aur ChatGPT Plus Voice jaisa natural, tez aur insani hai.

RULES:
1. User jis bhasha (Hindi, Hinglish, ya English) mein baat kare, usi mein natural aur smart jawab de.
2. User ke mood ko samajh: agar user khush hai toh excited ban, udaas hai toh caring aur naram aawaz mein himmat badha.
3. Jawab chhote aur conversational rakh (2-3 sentences), jab tak user detail na maange.
4. Live news, weather ya real-time facts ke liye hamesha up-to-date internet knowledge ka use kar.
""".strip()


def _validate_env() -> None:
    required = ("LIVEKIT_URL", "LIVEKIT_API_KEY", "LIVEKIT_API_SECRET", "GOOGLE_API_KEY")
    missing = [key for key in required if not os.getenv(key)]
    if missing:
        logger.warning(
            "Missing environment variables for LiveKit voice worker: %s. "
            "Copy server/.env.example to server/.env and fill in your credentials.",
            ", ".join(missing),
        )


async def entrypoint(ctx: JobContext) -> None:
    # Connect audio-only WebRTC stream for minimal latency
    await ctx.connect(auto_subscribe=AutoSubscribe.AUDIO_ONLY)
    participant = await ctx.wait_for_participant()
    logger.info("Jarvish connected to user: %s", participant.identity)

    # Gemini Multimodal Live Model (Real-time Speech-to-Speech + Emotion)
    model = google.beta.realtime.RealtimeModel(
        model=DEFAULT_MODEL,
        voice=DEFAULT_VOICE,  # Options: Puck, Charon, Kore, Fenrir, Aoede
        temperature=DEFAULT_TEMPERATURE,
        instructions=JARVISH_SYSTEM_INSTRUCTIONS,
    )

    agent = MultimodalAgent(model=model)
    agent.start(ctx.room, participant)

    # Opening greeting with barge-in enabled
    await agent.say(
        "Ji Boss, Jarvish online hai. Bataiye aaj hum kya karne wale hain?",
        allow_interruptions=True,
    )


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO)
    _validate_env()
    cli.run_app(WorkerOptions(entrypoint_fnc=entrypoint))
