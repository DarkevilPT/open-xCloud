package com.openxcloud.auth

import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileTest {

    private val payload = """
        {
          "profileUsers": [
            {
              "id": "2535400000000000",
              "hostId": "2535400000000000",
              "settings": [
                {"id": "Gamertag", "value": "DarkevilPT"},
                {
                  "id": "GameDisplayPicRaw",
                  "value": "https://images-eds-ssl.xboxlive.com/image?url=abc&format=png&h=130&w=130"
                }
              ],
              "isSponsoredUser": false
            }
          ]
        }
    """.trimIndent()

    @Test
    fun readsTheGamertagAndTheGamerpic() {
        val (tag, pic) = AuthRepository.parseProfile(payload)
        assertEquals("DarkevilPT", tag)
        assertEquals("https://images-eds-ssl.xboxlive.com/image?url=abc&format=png&h=130&w=130", pic)
    }

    @Test
    fun fallsBackToTheDisplayPicWhenTheGameOneIsMissing() {
        val body = """{"profileUsers":[{"settings":[{"id":"DisplayPicRaw","value":"https://cdn/pic.png"}]}]}"""
        assertEquals("https://cdn/pic.png", AuthRepository.parseProfile(body).second)
    }

    @Test
    fun anEmptyOrUnexpectedPayloadIsNotAPicture() {
        assertEquals("" to "", AuthRepository.parseProfile("{}"))
        assertEquals("" to "", AuthRepository.parseProfile("not json"))
    }
}
