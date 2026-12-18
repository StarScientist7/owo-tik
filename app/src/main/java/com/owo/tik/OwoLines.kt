package com.owo.tik

// What OWO says. Short (fits a little speech bubble), friendly, never pushy.
// Facts are well-established ones only: OWO must never teach anyone something false.

import kotlin.random.Random

object OwoLines {
    private fun pick(vararg s: String) = s[Random.nextInt(s.size)]

    /** under the % while TIK works. Silly, never about the mark (that step stays invisible) */
    val WORKING = listOf(
        "tightening the bolts on every pixel 🔩",
        "drilling the bytes into place 🛠",
        "untangling the internet cables 🧶",
        "asking the server nicely. twice.",
        "polishing each frame by hand ✨",
        "feeding the hamster that runs the Wi-Fi 🐹",
        "sweeping up loose bytes 🧹",
        "counting pixels… 1, 2, lots",
        "stitching the sound to the picture 🧵",
        "OWO is carrying it home on his head 📦",
        "warming up the film projector 🎞",
        "teaching the bits to stand in a straight line",
        "wrapping your file in bubble wrap 🫧",
        "screwing in the last few seconds 🪛",
        "blowing on it so it cools down 🌬",
        "ironing out the wrinkles in the video 👕",
        "oiling the download gears ⚙️",
        "folding the video neatly so it fits 📐",
        "OWO is pedalling the server bicycle 🚲",
        "shaking the last bytes out of the bag 🛍",
        "hammering the frames flat 🔨",
        "pouring the sound in slowly. no spills 🥤",
        "giving every pixel a fresh haircut 💈",
        "tuning the colours like a guitar 🎸",
        "packing it tighter than a taxi at rush hour 🚐",
        "asking the cloud to hurry up ☁️",
        "stacking frames like chapati 🫓",
        "dusting off the old film reel 🎥",
        "glueing the seconds together 🧴",
        "OWO is double-checking the screws 🔧",
    )

    /** a download title, trimmed for a bubble */
    fun short(t: String): String {
        val c = t.replace(Regex("""\s+"""), " ").replace(Regex("""#\S+"""), "").trim().ifEmpty { "that one" }
        return if (c.length <= 26) c else c.take(24).trimEnd(' ', '-', ',', '.') + "…"
    }

    fun saved(kind: String, title: String): String {
        val t = short(title)
        return when (kind) {
            "audio" -> pick("enjoy “$t” 🎧", "“$t”… good taste ♪", "“$t” is in your music now. play it loud!", "put “$t” on repeat?")
            "picture" -> pick("framed it! 📸", "nice shot: “$t”", "straight into your gallery ✨")
            else -> pick("“$t” is on your shelf 🎬", "grab some popcorn: “$t” 🍿", "“$t”, saved and ready!", "your video is ready to watch 🎞")
        }
    }

    /** every 5th download, quoting the one that got there */
    fun milestone(n: Int, title: String): String {
        val t = short(title)
        return when {
            n == 5 -> "5 downloads! “$t” made it to #5 ✨"
            n == 10 -> "10 downloads! you're a regular now 🎉"
            n == 25 -> "25! “$t” joins a proper collection"
            n == 50 -> "50 downloads!! the lab is proud of you 🧪"
            n == 100 -> "100!!! you're a TIK legend. “$t” is #100 👑"
            n % 50 == 0 -> "$n downloads! still going strong 💪"
            else -> pick("that's $n! “$t” makes a fine #$n", "download #$n: “$t” ✨", "$n saved! the shelf is filling up")
        }
    }

    fun paste(url: String): String {
        val u = url.lowercase()
        return when {
            "tiktok" in u -> pick("ooh, a TikTok!", "a TikTok! what are we grabbing?")
            "youtu" in u -> pick("YouTube! video or song?", "ooh, YouTube. song or video?")
            "instagram" in u -> pick("an Insta link, nice!", "ooh, Instagram!")
            "x.com" in u || "twitter" in u -> "a post from X! let's see"
            "facebook" in u || "fb.watch" in u -> "a Facebook video? let's try!"
            else -> pick("a link! pick video, audio or picture", "got it! what shall we grab?")
        }
    }

    fun failed() = pick("that one fought back… try again in a bit?", "hmm, no luck. is the link private?", "oops! let's give it another go")
    fun tap() = pick("hi!", "hehe, that tickles", "OWO at your service!", "need something? paste a link!", "o w o")
    fun wake() = pick("I was NOT asleep 👀", "huh? I'm up, I'm up!", "five more minutes…")
    fun drop() = pick("wheee!", "again! again!", "I can fly!", "whoa, careful!")
    fun queued() = pick("I'll grab it on free Wi-Fi 📶", "saved for later. no data used!")

    fun fact() = "did you know? " + FACTS[Random.nextInt(FACTS.size)]
    private val FACTS = listOf(
        "the first YouTube video, “Me at the zoo”, is just 19 seconds long.",
        "most films run at 24 frames every second.",
        "an MP3 is about a tenth the size of the same song on a CD.",
        "“pixel” is short for “picture element”.",
        "the first music video on MTV was “Video Killed the Radio Star”.",
        "vinyl records usually spin at 33⅓ or 45 turns a minute.",
        "early camera flashes burned magnesium powder, with a bang!",
        "shaking a Polaroid photo doesn't help it develop.",
        "the first song played on Mars was by will.i.am, in 2012.",
        "1 GB holds about 250 songs.",
        "TikTok has a Chinese sister app, Douyin. It came first, in 2016.",
        "octopuses have three hearts.",
        "bananas are berries, but strawberries aren't.",
        "a day on Venus is longer than its whole year.",
        "sharks are older than trees.",
        "sound travels about 4 times faster in water than in air.",
        "sunlight takes about 8 minutes to reach Earth.",
        "a group of flamingos is called a flamboyance.",
        "butterflies taste with their feet.",
        "koalas can sleep up to 20 hours a day.",
        "your phone's GPS corrects for Einstein's relativity to stay accurate.",
        "the Eiffel Tower grows a few centimetres taller in summer heat.",
        "the “@” sign was used by traders centuries before email.",
        "honey found in ancient Egyptian tombs was still edible.",
        "a bolt of lightning is hotter than the surface of the Sun.",
    )
}
