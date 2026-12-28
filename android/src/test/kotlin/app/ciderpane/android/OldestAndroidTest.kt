package app.ciderpane.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The shared modules are compiled against Java itself, which has more than an old Android does. What is missing there
 * only shows when it is reached, as a crash, and lint doesn't look into these modules.
 */
class OldestAndroidTest {
    private class Known(val since: Int, val parents: Map<String, Int>, val members: Map<String, Int>)

    private val known: Map<String, Known> = run {
        fun Element.children() = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }
        fun Element.since(otherwise: Int) = getAttribute("since").substringBefore('.').toIntOrNull() ?: otherwise
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(System.getProperty("ciderpane.apiVersions")))
        document.documentElement.children().filter { it.tagName == "class" }.associate { type ->
            val since = type.since(1)
            val (parents, members) = type.children().partition { it.tagName == "extends" || it.tagName == "implements" }
            type.getAttribute("name") to Known(since, parents.associate { it.getAttribute("name") to it.since(since) }, members.associate { it.getAttribute("name") to it.since(since) })
        }
    }

    /** The first Android whose [type] has [member], itself or from a parent. */
    private fun since(type: String, member: String): Int? {
        val it = known[type] ?: return null
        val own = it.members[member]
        if (member.startsWith("<init>")) return own
        return (it.parents.mapNotNull { (parent, since) -> since(parent, member)?.let { maxOf(it, since) } } + listOfNotNull(own)).minOrNull()
    }

    /** Every class, method and field of Java that a class file names. */
    private fun uses(file: InputStream): Set<Pair<String, String>> {
        val input = DataInputStream(file.buffered())
        assertEquals(0xCAFEBABE.toInt(), input.readInt())
        input.readInt()
        val size = input.readUnsignedShort()
        val texts = arrayOfNulls<String>(size)
        val pairs = HashMap<Int, Triple<Int, Int, Int>>()
        var at = 1
        while (at < size) {
            when (val tag = input.readUnsignedByte()) {
                1 -> texts[at] = input.readUTF()
                3, 4 -> input.readInt()
                5, 6 -> { input.readLong(); at++ }
                7, 8, 16, 19, 20 -> pairs[at] = Triple(tag, input.readUnsignedShort(), 0)
                9, 10, 11, 12, 17, 18 -> pairs[at] = Triple(tag, input.readUnsignedShort(), input.readUnsignedShort())
                15 -> { input.readUnsignedByte(); input.readUnsignedShort() }
                else -> error("constant $tag")
            }
            at++
        }
        fun type(at: Int) = texts[pairs.getValue(at).second]!!
        return pairs.values.mapNotNullTo(HashSet()) { (tag, first, second) ->
            when (tag) {
                7 -> texts[first]!! to ""
                9, 10, 11 -> {
                    val (_, name, form) = pairs.getValue(second)
                    type(first) to texts[name]!! + if (tag == 9) "" else texts[form]!!
                }
                else -> null
            }
        }.filterTo(HashSet()) { (type, _) -> type.startsWith("java/") || type.startsWith("javax/") }
    }

    @Test
    fun `the shared code uses nothing that Android 11 lacks`() {
        val shared = System.getProperty("ciderpane.shared").split(File.pathSeparator).map(::File)
        assertTrue("$shared", shared.size >= 4 && shared.all { it.exists() })
        var count = 0
        val newer = sortedSetOf<String>()
        for (jar in shared) ZipFile(jar).use { zip ->
            for (entry in zip.entries().asSequence().filter { it.name.endsWith(".class") }) {
                val uses = zip.getInputStream(entry).use(::uses)
                count += uses.size
                for ((type, member) in uses) {
                    val since = if (member.isEmpty()) known[type]?.since else since(type, member)
                    if (since != null && since > OLDEST && type !in REWRITTEN && "$type.$member" !in UNREACHED) newer += "${entry.name}: $type.$member is new in $since"
                }
            }
        }
        assertTrue("only $count", count > 1000)
        assertEquals("", newer.joinToString("\n"))
    }

    private companion object {
        const val OLDEST = 30

        /** The Android build turns these into code of its own. */
        val REWRITTEN = setOf("java/lang/runtime/SwitchBootstraps")

        /** Comes after a look for a class that Android doesn't have, which ends it there. */
        val UNREACHED = setOf("java/net/Socket.setOption(Ljava/net/SocketOption;Ljava/lang/Object;)Ljava/net/Socket;")
    }
}
