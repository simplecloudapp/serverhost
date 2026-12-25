package app.simplecloud.serverhost.detekt

import org.w3c.dom.Element
import java.io.File
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Fails if the detekt baselines given as arguments list findings of [StyleGuideRules]. A missing baseline file has no
 * findings. Run by the `checkDetektBaseline` Gradle task.
 */
fun main(args: Array<String>) {
    val findings = args.map(::File).flatMap(::styleGuideFindings)
    check(findings.isEmpty()) {
        "The detekt baseline must not list style-guide findings; fix them instead:\n" + findings.joinToString("\n")
    }
}

/**
 * The baseline IDs (`RuleId:File:signature`, as detekt writes them) of style-guide rules, both current and manually
 * suppressed ones. The XML is parsed, so entities and CDATA sections can't hide an ID; a DOCTYPE is rejected.
 */
fun styleGuideFindings(baseline: File): List<String> = when {
    baseline.isFile -> baselineIds(baseline).filter { StyleGuideRules.contains(it.substringBefore(':')) }
    else -> emptyList()
}

private fun baselineIds(baseline: File): List<String> {
    val factory = DocumentBuilderFactory.newInstance()
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
    val ids = factory.newDocumentBuilder().parse(baseline).getElementsByTagName("ID")
    return (0 until ids.length).map { (ids.item(it) as Element).textContent.trim() }
}
