package com.madrestacoshop.orderpad.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import org.w3c.dom.NodeList
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.xpath.XPathConstants
import javax.xml.xpath.XPathFactory

/** What the app packages is what the public page says, all of it and in the same order. */
class PrivacyPolicyTest {
    private val page = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(File(System.getProperty("orderpad.policy.page")!!))
    private val packaged = parsePolicy(File(System.getProperty("orderpad.policy.asset")!!).readText())

    private fun select(path: String): List<Element> {
        val found = XPathFactory.newInstance().newXPath().evaluate(path, page, XPathConstants.NODESET) as NodeList
        return (0 until found.length).map { found.item(it) as Element }
    }

    private fun String.folded() = replace(Regex("[ \\t\\r\\n]+"), " ").trim(' ')

    @Test
    fun everyHeadingAndParagraphIsPackagedInOrder() {
        val blocks = select("//article[@id='policy']//*[self::h1 or self::h2 or self::p]")
        assertEquals(blocks.map { PolicyBlock(it.tagName, it.textContent.folded()) }, packaged)
    }

    @Test
    fun noTextOfThePolicyIsLeftOut() {
        val whole = select("//article[@id='policy']").single().textContent
        val space = Regex("[ \\t\\r\\n]+")
        assertEquals(whole.replace(space, ""), packaged.joinToString("") { it.text }.replace(space, ""))
    }
}
