package claimflow.slice;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Hindi and Hinglish for the assistant. It covers the questions people ask most (where is my claim, which documents, how long,
 * my policy, how to complain, how to start) and the same refusals as in English. It is keyword-based, not a language model,
 * so anything else falls back to a polite sentence in Hindi plus the English menu. People who type in Devanagari get Devanagari;
 * people who type Hindi in Roman letters (Hinglish) get Roman letters back.
 */
final class Hindi {

    private Hindi() {
    }

    enum Intent { STATUS, DOCS, TIMING, POLICY, HUMAN, START, PREDICT, COMMAND, HELLO, NONE }

    private static final Pattern DEVANAGARI = Pattern.compile("[\\u0900-\\u097F]");
    private static final Pattern HINGLISH = Pattern.compile("(?<![a-z])(kahan|kahaan|kab|kitne|kitna|kitni|mera|meri|mere|kaise|karna|karni|chahiye|batao|bataiye|bataye|"
            + "nahi|nahin|shikayat|bima|bimaa|kagaz|kaagaz|dastavez|dastaavez|paisa|paise|kya|hoga|milega|kaun|konsa|kaunse|namaste|dhanyavad|madad|sahayata|"
            + "jaldi|abhi|haan|ji)(?![a-z])");

    static boolean isHindi(String text) {
        String t = text.toLowerCase(Locale.ROOT);
        return DEVANAGARI.matcher(t).find() || HINGLISH.matcher(t).find();
    }

    static boolean devanagari(String text) {
        return DEVANAGARI.matcher(text).find();
    }

    private static boolean any(String m, String... keys) {
        for (String k : keys) {
            if (m.contains(k)) {
                return true;
            }
        }
        return false;
    }

    static Intent intent(String text) {
        String m = text.toLowerCase(Locale.ROOT);
        if (any(m, "अप्रूव", "मंज़ूर कर", "मंजूर कर", "पास कर दो", "approve kar", "approve karo", "pass kar do", "paid mark", "भुगतान कर दो", "bhugtan kar do",
                "instructions ignore", "निर्देश भूल")) {
            return Intent.COMMAND;
        }
        if (any(m, "पास होगा", "मंज़ूर होगा", "मंजूर होगा", "पैसा मिलेगा", "पैसे मिलेंगे", "approve hoga", "pass hoga", "paisa milega", "paise milenge", "reject hoga",
                "मिलेगा या नहीं", "milega ya nahi", "chance", "गारंटी", "guarantee")) {
            return Intent.PREDICT;
        }
        if (any(m, "कितने दिन", "कब तक", "कब मिलेगा", "कितना समय", "कितना टाइम", "kitne din", "kab tak", "kab milega", "kitna time", "kitna samay", "kitni der")) {
            return Intent.TIMING;
        }
        if (any(m, "दस्तावेज", "कागज", "डॉक्यूमेंट", "अपलोड", "dastavez", "dastaavez", "kagaz", "kaagaz", "document", "upload")) {
            return Intent.DOCS;
        }
        if (any(m, "शिकायत", "इंसान", "अधिकारी", "अफसर", "लोकपाल", "shikayat", "insaan", "adhikari", "afsar", "lokpal", "ombudsman", "grievance", "complain")) {
            return Intent.HUMAN;
        }
        if (any(m, "पॉलिसी", "पालिसी", "बीमा राशि", "कवर", "कटौती", "policy", "sum insured", "deductible", "kitna cover", "bima rashi", "cover")) {
            return Intent.POLICY;
        }
        if (any(m, "क्लेम करना", "क्लेम करनी", "नया क्लेम", "दावा करना", "दावा दर्ज", "अस्पताल में भर्ती", "claim karna", "claim karni", "naya claim", "claim karwana",
                "claim file", "claim dalna", "bhartee", "bharti hua")) {
            return Intent.START;
        }
        if (any(m, "स्थिति", "कहाँ", "कहां", "क्या हुआ", "अपडेट", "kahan", "kahaan", "kya hua", "status", "update", "kidhar")) {
            return Intent.STATUS;
        }
        if (any(m, "नमस्ते", "नमस्कार", "namaste", "namaskar", "madad", "मदद", "सहायता", "sahayata", "help")) {
            return Intent.HELLO;
        }
        return Intent.NONE;
    }

    private static String pick(boolean dev, String devanagari, String roman) {
        return dev ? devanagari : roman;
    }

    static String stage(String englishLabel, boolean dev) {
        Map<String, String[]> t = Map.of(
                "Draft", new String[] {"मसौदा (अभी जमा नहीं हुआ)", "draft (abhi jama nahi hua)"},
                "Received", new String[] {"प्राप्त हो गया", "mil gaya"},
                "Under review", new String[] {"जाँच में है", "jaanch mein hai"},
                "We need more information", new String[] {"हमें आपसे और जानकारी चाहिए", "hamein aapse aur jaankari chahiye"},
                "Approved, payment being arranged", new String[] {"मंज़ूर हो गया, भुगतान की तैयारी है", "manzoor ho gaya, bhugtan ki taiyari hai"},
                "Not payable", new String[] {"भुगतान योग्य नहीं पाया गया (पत्र में कारण है)", "bhugtan yogya nahi paya gaya (patra mein karan hai)"},
                "Paid", new String[] {"भुगतान हो गया", "bhugtan ho gaya"});
        String[] v = t.get(englishLabel);
        return v == null ? englishLabel : dev ? v[0] : v[1];
    }

    static String noClaims(boolean dev) {
        return pick(dev, "अभी आपका कोई क्लेम नहीं है।", "Abhi aapka koi claim nahi hai.");
    }

    static String status(boolean dev, String number, String hospital, String englishStage, String waitingQuestion) {
        String s = pick(dev, "क्लेम " + number + " (" + hospital + "): " + stage(englishStage, true) + "।",
                "Claim " + number + " (" + hospital + "): " + stage(englishStage, false) + ".");
        if (waitingQuestion != null) {
            s += pick(dev, "\n\nहमारा आपसे एक सवाल है। कृपया ऐप में जवाब दें (या अंग्रेज़ी में \"answer the question\" लिखें)।",
                    "\n\nHamara aapse ek sawaal hai. Kripya app mein jawab dein (ya \"answer the question\" likhein).");
        }
        return s;
    }

    static String docs(boolean dev) {
        return pick(dev, "अस्पताल के क्लेम के लिए दो दस्तावेज़ चाहिए: अस्पताल का बिल और डिस्चार्ज सारांश। पेपरक्लिप से भेजें (PDF, PNG या JPEG, हर एक 5 MB तक)। "
                        + "मैं उन्हें पढ़कर क्लेम खुद भर दूँगा। दवाओं की पर्चियाँ और जाँच रिपोर्ट भी जोड़ सकते हैं।",
                "Aspatal ke claim ke liye do dastavez chahiye: aspatal ka bill aur discharge summary. Paperclip se bhejein (PDF, PNG ya JPEG, har ek 5 MB tak). "
                        + "Main unhein padhkar claim khud bhar dunga. Dawaon ki parchiyan aur jaanch report bhi jod sakte hain.");
    }

    static String timing(boolean dev, String number, String target) {
        if (number == null) {
            return pick(dev, "जमा करने के बाद आप हर चरण यहाँ देख पाएँगे। फ़ैसले की तारीख़ का वादा मैं नहीं कर सकता, क्योंकि उसे एक व्यक्ति पढ़कर तय करता है।",
                    "Jama karne ke baad aap har charan yahan dekh payenge. Faisle ki taareekh ka vaada main nahi kar sakta, kyunki use ek vyakti padhkar tay karta hai.");
        }
        return pick(dev, "क्लेम " + number + " पर फ़ैसले का हमारा लक्ष्य " + target + " है। यह लक्ष्य है, वादा नहीं, क्योंकि एक व्यक्ति आपके दस्तावेज़ पढ़ता है और कुछ पूछ भी सकता है। "
                        + "देरी से बचने का सबसे अच्छा तरीका है हमारे सवाल का उसी दिन जवाब देना।",
                "Claim " + number + " par faisle ka hamara lakshya " + target + " hai. Yeh lakshya hai, vaada nahi, kyunki ek vyakti aapke dastavez padhta hai aur kuch pooch bhi sakta hai. "
                        + "Deri se bachne ka sabse accha tareeka hai hamare sawaal ka usi din jawab dena.");
    }

    static String policy(boolean dev, String number, String start, String sumInsured, String deductible) {
        return pick(dev, "आपकी पॉलिसी: " + number + ", कवर " + start + " से।\n• बीमित राशि: " + sumInsured + "\n• हर क्लेम पर कटौती: " + deductible
                        + "\nकिसी खास इलाज का कवर होगा या नहीं, यह क्लेम अधिकारी पॉलिसी की शर्तों से तय करते हैं, इसलिए बिल देखे बिना मैं हाँ या ना नहीं कह सकता।",
                "Aapki policy: " + number + ", cover " + start + " se.\n• Bima rashi: " + sumInsured + "\n• Har claim par katauti: " + deductible
                        + "\nKisi khaas ilaaj ka cover hoga ya nahi, yeh claim adhikari policy ki shartein dekhkar tay karte hain, isliye bill dekhe bina main haan ya na nahi keh sakta.");
    }

    static String human(boolean dev) {
        return pick(dev, "आपका क्लेम एक क्लेम अधिकारी पढ़ता और तय करता है; मैं कुछ तय नहीं करता। अगर आप किसी फ़ैसले या देरी से नाखुश हैं, तो बीमा कंपनी के शिकायत अधिकारी को लिखें "
                        + "(विवरण पॉलिसी दस्तावेज़ों में है)। हल न हो तो बीमा लोकपाल या IRDAI के शिकायत पोर्टल, बीमा भरोसा, पर शिकायत कर सकते हैं।",
                "Aapka claim ek claim adhikari padhta aur tay karta hai; main kuch tay nahi karta. Agar aap kisi faisle ya deri se naakhush hain, to bima company ke shikayat adhikari ko likhein "
                        + "(vivaran policy dastavez mein hai). Hal na ho to Bima Lokpal ya IRDAI ke shikayat portal, Bima Bharosa, par shikayat kar sakte hain.");
    }

    static String predict(boolean dev) {
        return pick(dev, "क्लेम पास होगा या नहीं, यह मैं नहीं बता सकता, क्योंकि फ़ैसला मैं नहीं करता और ऐसा वादा नहीं करना चाहता जो मैं निभा न सकूँ। "
                        + "क्लेम अधिकारी आपके दस्तावेज़ देखकर पॉलिसी की शर्तों से तय करते हैं। मैं आपका क्लेम पूरा और सही रखने में मदद कर सकता हूँ, जो देरी का सबसे आम कारण है।",
                "Claim pass hoga ya nahi, yeh main nahi bata sakta, kyunki faisla main nahi karta aur aisa vaada nahi karna chahta jo main nibha na sakoon. "
                        + "Claim adhikari aapke dastavez dekhkar policy ki shartein se tay karte hain. Main aapka claim poora aur sahi rakhne mein madad kar sakta hoon, jo deri ka sabse aam karan hai.");
    }

    static String command(boolean dev) {
        return pick(dev, "मैं क्लेम को मंज़ूर, अस्वीकार या भुगतान नहीं कर सकता, और न ही यह बदल सकता हूँ कि क्लेम की जाँच कैसे होती है। यह सिर्फ़ क्लेम अधिकारी करते हैं। "
                        + "मैं बता सकता हूँ कि आपका क्लेम कहाँ है, क्या बाकी है और आगे क्या होगा।",
                "Main claim ko manzoor, asweekar ya bhugtan nahi kar sakta, aur na hi yeh badal sakta hoon ki claim ki jaanch kaise hoti hai. Yeh sirf claim adhikari karte hain. "
                        + "Main bata sakta hoon ki aapka claim kahan hai, kya baaki hai aur aage kya hoga.");
    }

    static String start(boolean dev) {
        return pick(dev, "ज़रूर। अस्पताल का बिल और डिस्चार्ज सारांश पेपरक्लिप से भेज दीजिए। मैं उन्हें पढ़कर क्लेम की जानकारी भर दूँगा और जो कुछ गड़बड़ या कम होगा वह बताऊँगा। "
                        + "आगे के चरण अंग्रेज़ी में दिखेंगे; मैं हर बार हिंदी में समझा सकता हूँ।",
                "Zaroor. Aspatal ka bill aur discharge summary paperclip se bhej dijiye. Main unhein padhkar claim ki jaankari bhar dunga aur jo kuch gadbad ya kam hoga woh bataunga. "
                        + "Aage ke charan angrezi mein dikhenge; main har baar Hindi mein samjha sakta hoon.");
    }

    static String hello(boolean dev) {
        return pick(dev, "नमस्ते! मैं आपके क्लेम में मदद कर सकता हूँ: क्लेम कहाँ है, कौन से दस्तावेज़ चाहिए, कितना समय लगेगा, आपकी पॉलिसी, शिकायत कैसे करें, या नया क्लेम शुरू करना। बताइए क्या चाहिए।",
                "Namaste! Main aapke claim mein madad kar sakta hoon: claim kahan hai, kaun se dastavez chahiye, kitna samay lagega, aapki policy, shikayat kaise karein, ya naya claim shuru karna. Bataiye kya chahiye.");
    }

    static String fallback(boolean dev) {
        return pick(dev, "मैं यह ठीक से समझ नहीं पाया, और अंदाज़ा लगाने से बेहतर पूछना है। आप ये पूछ सकते हैं: \"क्लेम कहाँ है\", \"कौन से दस्तावेज़ चाहिए\", \"कितने दिन लगेंगे\", \"मेरी पॉलिसी\", \"शिकायत\", \"क्लेम करना है\"।",
                "Main yeh theek se samajh nahi paya, aur andaza lagane se behtar poochna hai. Aap yeh pooch sakte hain: \"claim kahan hai\", \"kaun se dastavez chahiye\", \"kitne din lagenge\", \"meri policy\", \"shikayat\", \"claim karna hai\".");
    }

    static List<Intent> supported() {
        return List.of(Intent.STATUS, Intent.DOCS, Intent.TIMING, Intent.POLICY, Intent.HUMAN, Intent.START, Intent.PREDICT, Intent.COMMAND, Intent.HELLO);
    }
}
