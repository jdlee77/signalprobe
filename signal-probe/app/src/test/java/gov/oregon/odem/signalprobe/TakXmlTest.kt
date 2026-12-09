package gov.oregon.odem.signalprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class TakXmlTest {
    @Test fun readsAtakPrefEntries() {
        val pref = """<?xml version='1.0' encoding='ASCII' standalone='yes'?>
            <preferences>
              <preference version="1" name="cot_streams">
                <entry key="count" class="class java.lang.Integer">1</entry>
                <entry key="description0" class="class java.lang.String">AT&amp;T &lt;Lab&gt; &#233;&#x41;</entry>
                <entry key='connectString0' class='class java.lang.String'> tak.example.org:8089:ssl </entry>
                <!-- <entry key="connectString0">commented.out:1:ssl</entry> -->
                <entry key="caPassword0" class="class java.lang.String"><![CDATA[p&ss<word>]]></entry>
                <entry key="empty0" class="class java.lang.String"/>
              </preference>
            </preferences>""".toByteArray()
        val e = TakXml.prefEntries(pref)
        assertEquals("1", e["count"])
        assertEquals("AT&T <Lab> éA", e["description0"])
        assertEquals("tak.example.org:8089:ssl", e["connectString0"])
        assertEquals("p&ss<word>", e["caPassword0"])
        assertEquals("", e["empty0"])
    }

    @Test fun readsTheServersNameEntriesWithOrWithoutNamespace() {
        val cfg = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <ns2:certificateConfig xmlns="http://bbn.com/marti/xml/config" xmlns:ns2="com.bbn.marti.config">
              <nameEntries><nameEntry name="O" value="TAK"/><nameEntry name="OU" value='Ops &amp; Planning'/></nameEntries>
            </ns2:certificateConfig>""".toByteArray()
        assertEquals(listOf("O" to "TAK", "OU" to "Ops & Planning"), TakXml.nameEntries(cfg))
        assertEquals(listOf("O" to "X"), TakXml.nameEntries("""<a><b:nameEntry name="O" value="X"></b:nameEntry></a>""".toByteArray()))
    }

    @Test fun refusesDoctypesSoNothingIsFetchedOrExpanded() {
        val xxe = """<?xml version="1.0"?><!DOCTYPE p [<!ENTITY x SYSTEM "file:///etc/passwd">]>
            <preferences><preference><entry key="connectString0">&x;</entry></preference></preferences>""".toByteArray()
        try { TakXml.prefEntries(xxe); fail() } catch (_: TakXml.BadXml) {}
        try { TakSetup.prefEntries(xxe); fail() } catch (e: TakSetupException) { assertTrue(e.message!!.contains(".pref")) }
    }

    @Test fun aByteOrderMarkIsFine() {
        assertEquals("1", TakXml.prefEntries("﻿<p><entry key=\"a\">1</entry></p>".toByteArray())["a"])
    }

    /**
     * Android's javax.xml parser refuses settings the desktop's accepts, so code that passed these
     * tests failed on phones (ParserConfigurationException, app 0.14.0). The app reads XML with TakXml only.
     */
    @Test fun appCodeDoesNotUseJavaxXml() {
        val main = File("src/main/java")
        if (!main.isDirectory) return
        val users = main.walk().filter { it.extension == "kt" && Regex("""^import javax\.xml""", RegexOption.MULTILINE).containsMatchIn(it.readText()) }.map { it.name }.toList()
        assertEquals(emptyList<String>(), users)
    }
}
