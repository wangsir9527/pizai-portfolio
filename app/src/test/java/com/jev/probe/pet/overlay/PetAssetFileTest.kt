package com.jev.probe.pet.overlay

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PetAssetFileTest {
    private val root = File("src/main/res/drawable-nodpi")
    // SHA-256 values are pinned from the reviewed source manifest's 56 paths.
    private val expectedSha256 = mapOf(
        "pet_action_jump_01.png" to "b7f1f04b0416ff55fc3f8e95f8653a8ed0c48cbce4c528d010a68ea083d477c6",
        "pet_action_jump_02.png" to "897cb0260c4c2c0c43117b0ac82929e1ab5d35b1534f1eaada445b2411231f86",
        "pet_action_jump_03.png" to "03455b204d87fed41414be90f5995139f0d28175078a49e1bbf6ba579a3e9426",
        "pet_action_jump_04.png" to "23513dfccd9cb5ed1031231e1d9e32c9dcf33a31e21b32a99a153537277d0225",
        "pet_action_look_left_01.png" to "f3fc112701a93283dff722d13a9b4ee40d612fcb68b478c583918984c4a6d660",
        "pet_action_look_left_02.png" to "8c31582779fa6f041e1610e7f9bcdf961f0f4dcd5c642bbcde397fb4f2ccc495",
        "pet_action_look_left_03.png" to "4d4f16a26e6c200113936d14b7910b47fbb6afab96a6f4570f0ec1a22e2b0e17",
        "pet_action_look_left_04.png" to "6ee7d2d6d3adf4f92fcb684d48d5dde59e11d6f0108fa104695ac1e92db7dcfb",
        "pet_action_look_right_01.png" to "59cb1b5df8de03e82456aa7ed73bf962da77dd3c093519dc576b61cb25eca487",
        "pet_action_look_right_02.png" to "b986bcbe6e11aada6b1745977f2c58a5d6267033da9b80be859d576424431a7e",
        "pet_action_look_right_03.png" to "e9548979918dbfcf3f00fcbc680bacd758ea9691e47ef1c300ba2b517ff4b0e8",
        "pet_action_look_right_04.png" to "967cc7b1333005e9c0a98221496721b7068d00389a969bf24977c6946e65cce5",
        "pet_action_sleep_01.png" to "f210ce9b9e208cd8a997c99b4e8505fb12d51f800f2d2dd2e6c85920c9cce018",
        "pet_action_sleep_02.png" to "4e075c57f6020e7e26286b51e75e92621170f64f194f5e58999f679fba5e92fa",
        "pet_action_sleep_03.png" to "5ccdfa2ce1f7ff94dd368604fdeaee44658c60deee68a1e42e0129a842218c2a",
        "pet_action_sleep_04.png" to "ff701edc94066d63d2a111a031ee63e1804b96dfcf81d4220c6b5617efef47f9",
        "pet_action_think_01.png" to "ff91ecdc0355a53ca0a4b7cb8eee2eb562d727c70fb98cf95550cb7b7bdbc5c8",
        "pet_action_think_02.png" to "13c85d9af6fe848cbb124f926f010e9ba306083e2c78b758530cdf02abb2ee10",
        "pet_action_think_03.png" to "1dddd289e372bd8259547e0349e3cdb7f000fc095d098ae16d74970d65acdb87",
        "pet_action_think_04.png" to "630a6d78f02610c34efdb6613d0eb910161fffc9374a98e15d814a94eba08ebc",
        "pet_action_wave_01.png" to "ff91ecdc0355a53ca0a4b7cb8eee2eb562d727c70fb98cf95550cb7b7bdbc5c8",
        "pet_action_wave_02.png" to "1d4f98f9834e08b1060423eb05950637598f112ee94fbea3269e5f96798b493e",
        "pet_action_wave_03.png" to "2fb7c8382dba85f81ebed3751ac127d5cd182ddc51b86bdf0b5906cc41dc0da0",
        "pet_action_wave_04.png" to "86520318829cb7dde358a38085863ef35fa9c0670ac45f99d7de6ccfdd17abc3",
        "pet_base_back.png" to "2fcd6c87d69b7a2c12a53f79e60f6db597ff887ff4ad4d915e37413511428b97",
        "pet_base_front.png" to "b00f470b2c3fd487bcff5af0eff449e25f2645f6725ba67acbd1fcafcdafefcd",
        "pet_base_left.png" to "4d4f16a26e6c200113936d14b7910b47fbb6afab96a6f4570f0ec1a22e2b0e17",
        "pet_base_right.png" to "e9548979918dbfcf3f00fcbc680bacd758ea9691e47ef1c300ba2b517ff4b0e8",
        "pet_bubble_danger.png" to "5fc05768ebfa8f72567d8d797632481412a5942cfb104fed0d0fa9bf17f3691c",
        "pet_bubble_idea.png" to "d605a69bcdf7f2df4e97146483a81178ee872894b253249e3c4bf8e905cd5491",
        "pet_bubble_normal.png" to "754710835fe7651ca76a13b14cba17b2b4157212335d25f176d7e303eb271727",
        "pet_bubble_positive.png" to "90daa6c54a66e2ecb06ce8010379381df45859577b469d96e816b8829c466625",
        "pet_bubble_warning.png" to "7323258c492a5eb7b8a32d7410afcaf69b00ab1808e2ee7d71165309d2f6627c",
        "pet_effect_bulb.png" to "eb4d9e9ff21302baec1ec2daa762ef221dd0beb4c2938d447cf6aeb02faf0b55",
        "pet_effect_exclamation.png" to "0e800e908c2c38be510e6cdf40eebb8662ef3e509807f70929a0d19c04075003",
        "pet_effect_heart.png" to "cbfe3f098d39ad51fbefb746f3a9cfb924a7b2299d267db2898462c4c010f394",
        "pet_effect_question.png" to "a1d6a57c078eab16ddf329f9cfecd885e3f6dad1faf045c09a2d58f10771b2ae",
        "pet_effect_sparkle.png" to "b678408e9d48b667a49cd6d2e67af9b0a79194b3ca00c493d2607a8ecdb7da4c",
        "pet_effect_sweat.png" to "3d28b432321a22c69d2a1a0c825456175edf6340c2e3e3eef9ee5107540a7246",
        "pet_effect_zzz.png" to "4e14c8d25bbd736b54ecf977bcc0303841ae6c7e08486262685e9b729243c30a",
        "pet_emotion_angry.png" to "2e06ca3a72731412ee3786fe5dbe1063deb56ad6099356ca385e258840ae9a29",
        "pet_emotion_cheer.png" to "4eb8f44b65f5258c42d68850498334862dd6fc67b88eae89105fd090e2ecfd3f",
        "pet_emotion_confused.png" to "bfe00551be5e978718b549dc7bdf2b44876e4b6aab02a73523775d1091c74542",
        "pet_emotion_gossip.png" to "834581c35198d423b292f5934550c6a98050e3350853ed38be936355c602e208",
        "pet_emotion_happy.png" to "2fb7c8382dba85f81ebed3751ac127d5cd182ddc51b86bdf0b5906cc41dc0da0",
        "pet_emotion_idle.png" to "ff91ecdc0355a53ca0a4b7cb8eee2eb562d727c70fb98cf95550cb7b7bdbc5c8",
        "pet_emotion_love.png" to "02bf280772064aee4cacf2505a86fc99c42e518d72d7b5ae86e523fb371f9228",
        "pet_emotion_notice.png" to "25f55c2ea1bbe6470cb03b835672558c1c5c71229502999ad106cae08514192c",
        "pet_emotion_proud.png" to "3ee322afe507800ce260b1a37b6bd33d68c3df2b9385fc5edb0a62eb6c21d2bf",
        "pet_emotion_puzzled.png" to "5647c4fb00e40b4c42173056884de11a5ae14d54ecca00c44f44575a370c14c5",
        "pet_emotion_sad.png" to "3a6cc70051bda3c457fbe8fe1ca605a9cdc017589cebb88c50a0c250e8339d2a",
        "pet_emotion_shy.png" to "7d90c9fe33685c92afccff81e6a3dbb3cb3bc7a7685bf2e8db87705955cca05e",
        "pet_emotion_sleep.png" to "52874eae201a794e3631274ffd4b0f2b4ab92f370ddb74714da5c32786fad0c4",
        "pet_emotion_surprised.png" to "a23ea5c7f4289dc0a348a65d6f12abd2f90e9ef23fe37ca024c5937feba134f8",
        "pet_emotion_thinking.png" to "1dddd289e372bd8259547e0349e3cdb7f000fc095d098ae16d74970d65acdb87",
        "pet_emotion_warning.png" to "7d164750a58443b1932fcbfd7f52edd8039f8e8cd5ff213d0d6dd5cff2f060a6",
    )
    private val expected = buildSet {
        listOf("front", "left", "right", "back").forEach { add("pet_base_$it.png") }
        listOf("idle", "happy", "thinking", "notice", "surprised", "confused", "shy", "cheer",
            "puzzled", "angry", "sad", "warning", "proud", "sleep", "love", "gossip")
            .forEach { add("pet_emotion_$it.png") }
        listOf("heart", "question", "exclamation", "sparkle", "sweat", "zzz", "bulb")
            .forEach { add("pet_effect_$it.png") }
        listOf("normal", "positive", "idea", "warning", "danger")
            .forEach { add("pet_bubble_$it.png") }
        listOf("think", "wave", "jump", "look_left", "look_right", "sleep")
            .forEach { action -> (1..4).forEach { frame ->
                add("pet_action_${action}_${frame.toString().padStart(2, '0')}.png")
            } }
    }

    @Test fun runtime_png_set_is_exactly_the_reviewed_60_plus_twelve_ambient_frames() {
        assertEquals(56, expected.size)
        val actual = root.listFiles().orEmpty().filter { it.extension == "png" && it.name.startsWith("pet_") }
            .map { it.name }.toSet()
        val dock = setOf("pet_dock_left_open.png", "pet_dock_left_closed.png",
            "pet_dock_right_open.png", "pet_dock_right_closed.png")
        val ambient = (listOf("idle_closed", "idle_tail", "stand_left", "stand_right") +
            listOf("left", "right").flatMap { side -> (1..4).map { "walk_${side}_0$it" } })
            .map { "pet_ambient_$it.png" }.toSet()
        assertEquals(expected + dock + ambient, actual)
    }

    @Test fun imported_pngs_are_exact_reviewed_rgba_files() {
        assertEquals(expected, expectedSha256.keys)
        expectedSha256.forEach { (name, hash) ->
            val file = File(root, name)
            assertTrue("Missing $name", file.isFile)
            val bytes = file.readBytes()
            val actualHash = MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
            assertEquals(name, hash, actualHash)
            assertEquals(name, 6, bytes[25].toInt())
            val png = PngTestReader.read(bytes)
            assertEquals(name, 512, png.width)
            assertEquals(name, if (name.startsWith("pet_bubble_")) 256 else 512, png.height)
            assertEquals("$name upper left", 0, png.cornerAlpha[0])
            assertEquals("$name upper right", 0, png.cornerAlpha[1])
            assertEquals("$name lower left", 0, png.cornerAlpha[2])
            assertEquals("$name lower right", 0, png.cornerAlpha[3])
        }
    }

}
