package com.tvcast.receiver.dlna;

import com.tvcast.receiver.AppLog;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

/** Minimal SOAP 1.1 reader/writer for UPnP control requests. */
public final class Soap {

    public static final class Request {
        public String action = "";
        public final Map<String, String> args = new LinkedHashMap<>();

        public String arg(String name) {
            String v = args.get(name);
            return v == null ? "" : v;
        }
    }

    private Soap() {
    }

    public static Request parse(byte[] body) {
        Request req = new Request();
        if (body == null || body.length == 0) {
            return req;
        }
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true);
            f.setExpandEntityReferences(false);
            Document doc = f.newDocumentBuilder().parse(new ByteArrayInputStream(body));
            Element bodyEl = childByLocal(doc.getDocumentElement(), "Body");
            if (bodyEl == null) {
                return req;
            }
            Element action = firstElement(bodyEl);
            if (action == null) {
                return req;
            }
            req.action = localName(action);
            NodeList kids = action.getChildNodes();
            for (int i = 0; i < kids.getLength(); i++) {
                Node n = kids.item(i);
                if (n.getNodeType() == Node.ELEMENT_NODE) {
                    String text = n.getTextContent();
                    req.args.put(localName(n), text == null ? "" : text);
                }
            }
        } catch (Throwable t) {
            AppLog.w("Soap", "cannot parse control body: " + t);
        }
        return req;
    }

    public static String envelope(String serviceType, String action, String... nameValuePairs) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
        sb.append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" ")
                .append("s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">")
                .append("<s:Body>");
        sb.append("<u:").append(action).append("Response xmlns:u=\"").append(serviceType).append("\">");
        for (int i = 0; i + 1 < nameValuePairs.length; i += 2) {
            sb.append('<').append(nameValuePairs[i]).append('>')
                    .append(Didl.escape(nameValuePairs[i + 1]))
                    .append("</").append(nameValuePairs[i]).append('>');
        }
        sb.append("</u:").append(action).append("Response>");
        sb.append("</s:Body></s:Envelope>");
        return sb.toString();
    }

    public static String fault(int code, String description) {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><s:Fault>"
                + "<faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail>"
                + "<UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\">"
                + "<errorCode>" + code + "</errorCode>"
                + "<errorDescription>" + Didl.escape(description) + "</errorDescription>"
                + "</UPnPError></detail></s:Fault></s:Body></s:Envelope>";
    }

    private static String localName(Node n) {
        String ln = n.getLocalName();
        if (ln != null) {
            return ln;
        }
        String name = n.getNodeName();
        int c = name.indexOf(':');
        return c >= 0 ? name.substring(c + 1) : name;
    }

    private static Element childByLocal(Element parent, String local) {
        if (parent == null) {
            return null;
        }
        NodeList kids = parent.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node n = kids.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE && local.equals(localName(n))) {
                return (Element) n;
            }
        }
        return null;
    }

    private static Element firstElement(Element parent) {
        NodeList kids = parent.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            if (kids.item(i).getNodeType() == Node.ELEMENT_NODE) {
                return (Element) kids.item(i);
            }
        }
        return null;
    }
}
