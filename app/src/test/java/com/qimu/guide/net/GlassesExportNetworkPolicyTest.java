package com.qimu.guide.net;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;

import javax.xml.parsers.DocumentBuilderFactory;

import static org.junit.Assert.assertEquals;

/** Test the shipping policy explicitly. Debug has a different LAN configuration. */
public final class GlassesExportNetworkPolicyTest {
    @Test public void onlyTheGlassesFileServerCanUseHttp() throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Document config = factory.newDocumentBuilder().parse(
                new File("src/main/res/xml/network_security_config.xml"));
        Element base = (Element) config.getElementsByTagName("base-config").item(0);
        assertEquals("false", base.getAttribute("cleartextTrafficPermitted"));

        NodeList domains = config.getElementsByTagName("domain");
        int exceptions = 0;
        for (int i = 0; i < domains.getLength(); i++) {
            Element domain = (Element) domains.item(i);
            Element rule = (Element) domain.getParentNode();
            if (!"true".equals(rule.getAttribute("cleartextTrafficPermitted"))) continue;
            exceptions++;
            assertEquals("192.168.6.1", domain.getTextContent().trim());
            assertEquals("false", domain.getAttribute("includeSubdomains"));
        }
        assertEquals(1, exceptions);
    }
}
