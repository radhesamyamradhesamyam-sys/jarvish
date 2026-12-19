#include <jni.h>
#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <limits>
#include <string>
#include <string_view>

namespace {

// 64-bit FNV-1a Compile-Time & Runtime Binary Hash (case-insensitive for ASCII)
constexpr uint64_t FNV_OFFSET_BASIS = 14695981039346656037ULL;
constexpr uint64_t FNV_PRIME = 1099511628211ULL;

constexpr char ascii_lower(char c) {
    return (c >= 'A' && c <= 'Z') ? static_cast<char>(c + 32) : c;
}

constexpr uint64_t fnv1a_64(const char* str, size_t len) {
    uint64_t hash = FNV_OFFSET_BASIS;
    for (size_t i = 0; i < len; ++i) {
        hash ^= static_cast<uint8_t>(ascii_lower(str[i]));
        hash *= FNV_PRIME;
    }
    return hash;
}

constexpr uint64_t fnv1a_64(std::string_view sv) {
    return fnv1a_64(sv.data(), sv.size());
}

inline std::string trim_copy(std::string_view input) {
    size_t start = 0;
    while (start < input.size() && std::isspace(static_cast<unsigned char>(input[start]))) {
        ++start;
    }
    size_t end = input.size();
    while (end > start && std::isspace(static_cast<unsigned char>(input[end - 1]))) {
        --end;
    }
    return std::string(input.substr(start, end - start));
}

inline std::string to_lower_ascii(std::string_view input) {
    std::string out(input);
    for (char& c : out) {
        c = ascii_lower(c);
    }
    return out;
}

inline bool starts_with(std::string_view s, std::string_view prefix) {
    return s.size() >= prefix.size() && s.compare(0, prefix.size(), prefix) == 0;
}

inline bool contains(std::string_view s, std::string_view needle) {
    return s.find(needle) != std::string_view::npos;
}

// Fast native C++ recursive-descent math evaluator
// Supports: +, -, *, /, %, ^, parentheses, unary +/-, decimals, sqrt(), abs(), sin(), cos(), pi
class FastMathParser {
public:
    explicit FastMathParser(const std::string& expr) : src_(expr), pos_(0) {}

    double parse() {
        double result = parse_expression();
        skip_ws();
        if (pos_ != src_.size()) {
            return std::numeric_limits<double>::quiet_NaN();
        }
        return result;
    }

private:
    const std::string& src_;
    size_t pos_;

    void skip_ws() {
        while (pos_ < src_.size() && std::isspace(static_cast<unsigned char>(src_[pos_]))) {
            ++pos_;
        }
    }

    char peek() {
        skip_ws();
        return (pos_ < src_.size()) ? src_[pos_] : '\0';
    }

    double parse_expression() {
        double left = parse_term();
        while (true) {
            char op = peek();
            if (op == '+' || op == '-') {
                ++pos_;
                double right = parse_term();
                left = (op == '+') ? (left + right) : (left - right);
            } else {
                break;
            }
        }
        return left;
    }

    double parse_term() {
        double left = parse_power();
        while (true) {
            char op = peek();
            if (op == '*' || op == '/' || op == '%') {
                ++pos_;
                double right = parse_power();
                if (op == '*') {
                    left *= right;
                } else if (op == '/') {
                    if (std::fabs(right) < 1e-15) return std::numeric_limits<double>::quiet_NaN();
                    left /= right;
                } else {
                    if (std::fabs(right) < 1e-15) return std::numeric_limits<double>::quiet_NaN();
                    left = std::fmod(left, right);
                }
            } else {
                break;
            }
        }
        return left;
    }

    double parse_power() {
        double base = parse_unary();
        if (peek() == '^') {
            ++pos_;
            double exponent = parse_power();
            return std::pow(base, exponent);
        }
        return base;
    }

    double parse_unary() {
        char c = peek();
        if (c == '+') {
            ++pos_;
            return parse_unary();
        }
        if (c == '-') {
            ++pos_;
            return -parse_unary();
        }
        return parse_primary();
    }

    double parse_primary() {
        char c = peek();
        if (c == '(') {
            ++pos_;
            double val = parse_expression();
            if (peek() == ')') {
                ++pos_;
                return val;
            }
            return std::numeric_limits<double>::quiet_NaN();
        }

        if (std::isalpha(static_cast<unsigned char>(c))) {
            size_t start = pos_;
            while (pos_ < src_.size() && std::isalpha(static_cast<unsigned char>(src_[pos_]))) {
                ++pos_;
            }
            std::string ident = to_lower_ascii(std::string_view(src_).substr(start, pos_ - start));
            if (ident == "pi") {
                return 3.14159265358979323846;
            }
            if (peek() == '(') {
                ++pos_;
                double arg = parse_expression();
                if (peek() != ')') return std::numeric_limits<double>::quiet_NaN();
                ++pos_;
                if (ident == "sqrt") return (arg >= 0.0) ? std::sqrt(arg) : std::numeric_limits<double>::quiet_NaN();
                if (ident == "abs") return std::fabs(arg);
                if (ident == "sin") return std::sin(arg * 3.14159265358979323846 / 180.0);
                if (ident == "cos") return std::cos(arg * 3.14159265358979323846 / 180.0);
            }
            return std::numeric_limits<double>::quiet_NaN();
        }

        if (std::isdigit(static_cast<unsigned char>(c)) || c == '.') {
            const char* startPtr = src_.c_str() + pos_;
            char* endPtr = nullptr;
            double value = std::strtod(startPtr, &endPtr);
            if (endPtr == startPtr) {
                return std::numeric_limits<double>::quiet_NaN();
            }
            pos_ = static_cast<size_t>(endPtr - src_.c_str());
            return value;
        }

        return std::numeric_limits<double>::quiet_NaN();
    }
};

// Detects pure math expressions or expressions prefixed with "calculate"/"calc"/"math"
std::string extract_math_expression(const std::string& lowerTrimmed) {
    std::string candidate = lowerTrimmed;
    if (starts_with(candidate, "calculate ")) {
        candidate = trim_copy(std::string_view(candidate).substr(10));
    } else if (starts_with(candidate, "calc ")) {
        candidate = trim_copy(std::string_view(candidate).substr(5));
    } else if (starts_with(candidate, "eval ")) {
        candidate = trim_copy(std::string_view(candidate).substr(5));
    } else if (starts_with(candidate, "what is ")) {
        candidate = trim_copy(std::string_view(candidate).substr(8));
        if (!candidate.empty() && candidate.back() == '?') {
            candidate.pop_back();
            candidate = trim_copy(candidate);
        }
    }

    // Replace common spoken/Unicode operators
    std::string cleaned;
    cleaned.reserve(candidate.size());
    for (size_t i = 0; i < candidate.size(); ++i) {
        char ch = candidate[i];
        if (ch == 'x' && i > 0 && i + 1 < candidate.size() &&
            (std::isdigit(static_cast<unsigned char>(candidate[i - 1])) || candidate[i - 1] == ' ') &&
            (std::isdigit(static_cast<unsigned char>(candidate[i + 1])) || candidate[i + 1] == ' ')) {
            cleaned.push_back('*');
        } else {
            cleaned.push_back(ch);
        }
    }

    bool hasDigit = false;
    bool hasOperatorOrFunc = false;
    for (char ch : cleaned) {
        if (std::isdigit(static_cast<unsigned char>(ch))) hasDigit = true;
        if (ch == '+' || ch == '-' || ch == '*' || ch == '/' || ch == '%' || ch == '^' || ch == '(') {
            hasOperatorOrFunc = true;
        }
    }

    if (!hasDigit || !hasOperatorOrFunc) {
        return "";
    }

    FastMathParser parser(cleaned);
    double testVal = parser.parse();
    if (!std::isfinite(testVal)) {
        return "";
    }
    return cleaned;
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_UshaBinaryBridge_computeHash64(
    JNIEnv* env,
    jclass /* clazz */,
    jstring input
) {
    if (!input) return 0L;
    const char* str = env->GetStringUTFChars(input, nullptr);
    if (!str) return 0L;
    uint64_t h = fnv1a_64(str, std::strlen(str));
    env->ReleaseStringUTFChars(input, str);
    return static_cast<jlong>(h);
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_example_UshaBinaryBridge_processAudioBuffer(
    JNIEnv* env,
    jclass /* clazz */,
    jobject directBuffer,
    jint length
) {
    if (!directBuffer || length <= 1) return 0.0f;
    auto* pcm = static_cast<const int16_t*>(env->GetDirectBufferAddress(directBuffer));
    if (!pcm) return 0.0f;

    const jlong capacity = env->GetDirectBufferCapacity(directBuffer);
    const int safeLength = (capacity > 0 && length > capacity) ? static_cast<int>(capacity) : length;
    const int samples = safeLength / 2;
    if (samples <= 0) return 0.0f;

    double sumSq = 0.0;
    int zeroCrossings = 0;
    int16_t prev = pcm[0];

    for (int i = 0; i < samples; ++i) {
        const int16_t cur = pcm[i];
        const double norm = static_cast<double>(cur) / 32768.0;
        sumSq += norm * norm;
        if ((prev < 0 && cur >= 0) || (prev >= 0 && cur < 0)) {
            ++zeroCrossings;
        }
        prev = cur;
    }

    const double rms = std::sqrt(sumSq / static_cast<double>(samples));
    const double zcrEnergy = std::min(1.0, static_cast<double>(zeroCrossings) / static_cast<double>(samples) * 2.0);
    // Blend true RMS with subtle high-frequency energy for responsive holographic orb animation
    const double combined = std::clamp(rms * 1.15 + zcrEnergy * 0.12 * rms, 0.0, 1.0);
    return static_cast<jfloat>(combined);
}

extern "C" JNIEXPORT jdouble JNICALL
Java_com_example_UshaBinaryBridge_evalMathNative(
    JNIEnv* env,
    jclass /* clazz */,
    jstring expression
) {
    if (!expression) return std::numeric_limits<double>::quiet_NaN();
    const char* str = env->GetStringUTFChars(expression, nullptr);
    if (!str) return std::numeric_limits<double>::quiet_NaN();
    std::string expr(str);
    env->ReleaseStringUTFChars(expression, str);

    FastMathParser parser(expr);
    return parser.parse();
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_UshaBinaryBridge_dispatchBinaryCommand(
    JNIEnv* env,
    jclass /* clazz */,
    jstring rawInput
) {
    if (!rawInput) {
        return env->NewStringUTF("LOCAL_REPLY|Ji Sir, Jarvish online hai.");
    }

    const char* cStr = env->GetStringUTFChars(rawInput, nullptr);
    if (!cStr) {
        return env->NewStringUTF("NET_QUERY|");
    }
    const std::string original = trim_copy(cStr);
    env->ReleaseStringUTFChars(rawInput, cStr);

    if (original.empty()) {
        return env->NewStringUTF("LOCAL_REPLY|Ji Sir, Jarvish online hai.");
    }

    const std::string cmd = to_lower_ascii(original);
    const uint64_t exactHash = fnv1a_64(cmd);

    // O(1) Instant FNV-1a 64-bit Binary Hash Switch
    switch (exactHash) {
        case fnv1a_64("hi", 2):
        case fnv1a_64("hello", 5):
        case fnv1a_64("hey", 3):
        case fnv1a_64("namaste", 7):
        case fnv1a_64("jarvish", 7):
        case fnv1a_64("hey jarvish", 11):
        case fnv1a_64("1usha", 5):
        case fnv1a_64("hey 1usha", 9):
            return env->NewStringUTF("LOCAL_REPLY|Ji Sir, Jarvish online hai. Bataiye kya karna hai?");

        case fnv1a_64("torch on", 8):
        case fnv1a_64("torch jalao", 11):
        case fnv1a_64("flashlight on", 13):
        case fnv1a_64("light on", 8):
            return env->NewStringUTF("SYS_TORCH|ON");

        case fnv1a_64("torch off", 9):
        case fnv1a_64("torch band karo", 15):
        case fnv1a_64("flashlight off", 14):
        case fnv1a_64("light off", 9):
            return env->NewStringUTF("SYS_TORCH|OFF");

        case fnv1a_64("back", 4):
        case fnv1a_64("go back", 7):
        case fnv1a_64("piche", 5):
        case fnv1a_64("wapas", 5):
            return env->NewStringUTF("SYS_NAV|BACK");

        case fnv1a_64("home", 4):
        case fnv1a_64("go home", 7):
        case fnv1a_64("home screen", 11):
            return env->NewStringUTF("SYS_NAV|HOME");

        case fnv1a_64("scroll down", 11):
        case fnv1a_64("swipe up", 8):
        case fnv1a_64("niche scroll", 12):
            return env->NewStringUTF("SYS_SWIPE|DOWN");

        case fnv1a_64("scroll up", 9):
        case fnv1a_64("swipe down", 10):
        case fnv1a_64("upar scroll", 11):
            return env->NewStringUTF("SYS_SWIPE|UP");

        case fnv1a_64("zoom in", 7):
            return env->NewStringUTF("SYS_MULTITOUCH|ZOOM_IN");

        case fnv1a_64("zoom out", 8):
            return env->NewStringUTF("SYS_MULTITOUCH|ZOOM_OUT");

        case fnv1a_64("wifi settings", 13):
        case fnv1a_64("open wifi", 9):
        case fnv1a_64("wifi", 4):
            return env->NewStringUTF("SYS_SETTINGS|WIFI");

        case fnv1a_64("bluetooth settings", 18):
        case fnv1a_64("open bluetooth", 14):
        case fnv1a_64("bluetooth", 9):
            return env->NewStringUTF("SYS_SETTINGS|BLUETOOTH");

        case fnv1a_64("open settings", 13):
        case fnv1a_64("settings", 8):
            return env->NewStringUTF("SYS_SETTINGS|GENERAL");

        case fnv1a_64("open canvas", 11):
        case fnv1a_64("code canvas", 11):
        case fnv1a_64("open code", 9):
            return env->NewStringUTF("SYS_CANVAS|OPEN");

        case fnv1a_64("edit video", 10):
        case fnv1a_64("video edit", 10):
        case fnv1a_64("video editing", 13):
        case fnv1a_64("cinematic video", 15):
            return env->NewStringUTF("SRV_VIDEO_EDIT|input.mp4");

        case fnv1a_64("server status", 13):
        case fnv1a_64("check server", 12):
            return env->NewStringUTF("SRV_RUN_CODE|status");
    }

    // Native Math Tokenizer & Evaluator
    const std::string mathExpr = extract_math_expression(cmd);
    if (!mathExpr.empty()) {
        return env->NewStringUTF(("NATIVE_MATH|" + mathExpr).c_str());
    }

    // Fast Keyword / Prefix Intent Routing
    if (starts_with(cmd, "edit video ")) {
        std::string file = trim_copy(std::string_view(original).substr(11));
        return env->NewStringUTF(("SRV_VIDEO_EDIT|" + file).c_str());
    }
    if (starts_with(cmd, "run code ")) {
        std::string target = trim_copy(std::string_view(original).substr(9));
        return env->NewStringUTF(("SRV_RUN_CODE|" + target).c_str());
    }
    if (starts_with(cmd, "trigger workflow ") || starts_with(cmd, "n8n ")) {
        size_t skip = starts_with(cmd, "n8n ") ? 4 : 17;
        std::string url = trim_copy(std::string_view(original).substr(skip));
        return env->NewStringUTF(("SRV_N8N_WORKFLOW|" + url).c_str());
    }
    if (contains(cmd, "time") || contains(cmd, "samay") || contains(cmd, "baje") || contains(original, "समय")) {
        return env->NewStringUTF("SYS_TIME|NOW");
    }
    if (contains(cmd, "date") || contains(cmd, "today") || contains(cmd, "tareekh") || contains(cmd, "tarikh") || contains(original, "तारीख")) {
        return env->NewStringUTF("SYS_DATE|TODAY");
    }
    if (contains(cmd, "battery") || contains(cmd, "charge") || contains(original, "बैटरी")) {
        return env->NewStringUTF("SYS_BATTERY|LEVEL");
    }

    if (contains(cmd, "multitouch") || contains(cmd, "multi-touch") || contains(cmd, "pinch")) {
        const std::string mode = contains(cmd, "out") ? "ZOOM_OUT" : "ZOOM_IN";
        return env->NewStringUTF(("SYS_MULTITOUCH|" + mode).c_str());
    }
    if (starts_with(cmd, "swipe ")) {
        std::string dir = trim_copy(std::string_view(cmd).substr(6));
        return env->NewStringUTF(("SYS_SWIPE|" + dir).c_str());
    }
    if (starts_with(cmd, "tap ")) {
        std::string target = trim_copy(std::string_view(original).substr(4));
        return env->NewStringUTF(("SYS_TAP|" + target).c_str());
    }
    if (starts_with(cmd, "click ")) {
        std::string target = trim_copy(std::string_view(original).substr(6));
        return env->NewStringUTF(("SYS_TAP|" + target).c_str());
    }
    if (starts_with(cmd, "type ")) {
        std::string payload = trim_copy(std::string_view(original).substr(5));
        return env->NewStringUTF(("SYS_TYPE|" + payload).c_str());
    }
    if (starts_with(cmd, "open ")) {
        std::string target = trim_copy(std::string_view(original).substr(5));
        return env->NewStringUTF(("SYS_OPEN_APP|" + target).c_str());
    }
    if (contains(cmd, "kholo")) {
        std::string target = cmd;
        size_t pos = target.find("kholo");
        if (pos != std::string::npos) {
            target.erase(pos, 5);
        }
        return env->NewStringUTF(("SYS_OPEN_APP|" + trim_copy(target)).c_str());
    }
    if (contains(cmd, "on my screen") || contains(cmd, "read screen") || contains(cmd, "read this") ||
        contains(cmd, "ye kya likha hai") || contains(cmd, "yeh kya likha hai") ||
        contains(cmd, "kya likha hai") || contains(cmd, "screen par kya") ||
        contains(original, "स्क्रीन पढ़") || contains(original, "ये क्या लिखा है")) {
        return env->NewStringUTF(("SYS_SCREEN_READ|" + original).c_str());
    }
    if (contains(cmd, "torch on") || contains(cmd, "torch jalao")) {
        return env->NewStringUTF("SYS_TORCH|ON");
    }
    if (contains(cmd, "torch off") || contains(cmd, "torch band")) {
        return env->NewStringUTF("SYS_TORCH|OFF");
    }
    if (contains(original, "कैनवास")) {
        return env->NewStringUTF("SYS_CANVAS|OPEN");
    }
    if (contains(original, "पीछे") || contains(original, "वापस")) {
        return env->NewStringUTF("SYS_NAV|BACK");
    }
    if (contains(original, "होम")) {
        return env->NewStringUTF("SYS_NAV|HOME");
    }
    if (contains(original, "नीचे स्क्रॉल")) {
        return env->NewStringUTF("SYS_SWIPE|DOWN");
    }
    if (contains(original, "ऊपर स्क्रॉल")) {
        return env->NewStringUTF("SYS_SWIPE|UP");
    }

    return env->NewStringUTF(("NET_QUERY|" + original).c_str());
}
