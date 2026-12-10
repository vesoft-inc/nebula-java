/* Copyright (c) 2026 vesoft inc. All rights reserved.
 *
 * This source code is licensed under Apache 2.0 License.
 */

package com.vesoft.nebula.driver.graph.util;

import com.vesoft.nebula.driver.graph.utils.ClientVersion;
import java.io.File;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Assert;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

public class ClientVersionTest {

    @Test
    public void testClientVersionMatchesPom() throws Exception {
        File pomFile = new File("pom.xml");
        Assert.assertTrue("pom.xml should exist at " + pomFile.getAbsolutePath(), pomFile.exists());

        String pomVersion = extractPomVersion(pomFile);
        Assert.assertNotNull("Failed to extract version from " + pomFile.getAbsolutePath(),
                             pomVersion);
        Assert.assertEquals("ClientVersion.clientVersion should match pom.xml version",
                            pomVersion, ClientVersion.clientVersion);

        File parentPomFile = new File("../pom.xml");
        if (parentPomFile.exists()) {
            String parentPomVersion = extractPomVersion(parentPomFile);
            Assert.assertEquals("ClientVersion.clientVersion should match root pom.xml version",
                                parentPomVersion, ClientVersion.clientVersion);
        }
    }

    private String extractPomVersion(File pomFile) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        DocumentBuilder        builder = factory.newDocumentBuilder();
        Document               doc     = builder.parse(pomFile);
        Element                root    = doc.getDocumentElement();

        String directVersion = getDirectChildText(root, "version");
        if (directVersion != null) {
            return directVersion.trim();
        }

        NodeList children = root.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node.getNodeType() == Node.ELEMENT_NODE && "parent".equals(node.getNodeName())) {
                String parentVersion = getDirectChildText((Element) node, "version");
                if (parentVersion != null) {
                    return parentVersion.trim();
                }
            }
        }
        return null;
    }

    private String getDirectChildText(Element parent, String tagName) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node.getNodeType() == Node.ELEMENT_NODE && tagName.equals(node.getNodeName())) {
                return node.getTextContent();
            }
        }
        return null;
    }
}

