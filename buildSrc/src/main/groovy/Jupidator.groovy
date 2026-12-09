import groovy.text.Template
import groovy.text.XmlTemplateEngine
import groovy.xml.MarkupBuilder
import groovy.xml.XmlParser
import groovy.xml.XmlUtil
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class Jupidator {
    private static final String XML_TEMPLATE = '''\
        <version release="${releaseNum}" version="${version}">
        <description>${description}</description>
        <arch>$fileInfo</arch>
      </version>
'''
    private static final Template TEMPLATE = new XmlTemplateEngine().createTemplate(XML_TEMPLATE)

    String version
    String releaseNum
    String distributionFolder
    String distributionFolderRoot
    String basename
    String filename
    File releaseNotesActual
    Map replacements
    String urlroot
    boolean initialized

    Jupidator() {}

    Jupidator(Map props) {
        props.each { key, value ->
            if (this.hasProperty(key.toString())) this."${key}" = (key in ['distributionFolder', 'distributionFolderRoot'] ? value.toString() : value)
        }
    }

    private void initialize() {
        if (initialized) return
        filename = basename + '.xml'
        replacements = [APPHOME: '${APPHOME}', version: version, releaseNum: releaseNum]
        initialized = true
    }

    private List<Map<String, String>> getChanges(File source) {
        if (!source.isFile()) throw new FileNotFoundException("Release-Notizen nicht gefunden: ${source}")
        List<Map<String, String>> changes = []
        Map<String, String> current = null
        source.eachLine('UTF-8') { line ->
            if (line.startsWith('#') || line.startsWith('//')) return
            int splitAt = line.indexOf(']')
            if (splitAt >= 0) {
                if (current != null) changes << current
                current = [type: line.substring(0, splitAt).replace('[', '').trim(),
                           text: line.substring(splitAt + 1).trim()]
            } else if (current != null) {
                current.text += '\n' + line
            } else if (line.trim()) {
                current = [type: '', text: line.trim()]
            }
        }
        if (current != null) changes << current
        changes
    }

    private String makeDescription(List<Map<String, String>> changes) {
        def writer = new StringWriter()
        def builder = new MarkupBuilder(writer)
        builder.dl {
            changes.each { change ->
                dt {
                    b(change.type)
                    dd(change.text)
                }
            }
        }
        XmlUtil.escapeXml(writer.toString())
    }

    private String createFileInfo(String sourceDir, List<File> files) {
        StringBuilder result = new StringBuilder()
        files.each { File item ->
            String dest = item.name.toLowerCase(Locale.ROOT).endsWith('.exe') ? '${APPHOME}' : '${APPHOME}\\misc'
            result.append("<file destdir=\"${dest}\" name=\"${item.name}\" size=\"${item.length()}\" sourcedir=\"${sourceDir}\"/>\n")
        }
        result.toString()
    }

    private List<File> getFiles(String folderName) {
        File folder = new File(folderName)
        if (!folder.isDirectory()) throw new FileNotFoundException("Verzeichnis nicht gefunden: ${folder}")
        (folder.listFiles() ?: []).findAll { it.isFile() }.sort { it.name }
    }

    private static Node parse(File source) {
        if (!source.isFile()) throw new FileNotFoundException("Jupidator-XML nicht gefunden: ${source}")
        new XmlParser(false, true).parse(source)
    }

    private static void moveReplacing(File source, File target) {
        try {
            Files.move(source.toPath(), target.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    int process() {
        initialize()
        File root = new File(distributionFolderRoot)
        if (!root.exists() && !root.mkdirs()) throw new IOException("Verzeichnis kann nicht angelegt werden: ${root}")

        File previous = new File(root, "${basename}-previous.xml")
        File actual = new File(root, filename)
        File temp = new File(root, "${basename}-new.xml")
        Node document = parse(actual)

        if (!document.version) throw new IllegalStateException("Jupidator-XML enthält keinen version-Eintrag: ${actual}")
        if (document.version[0].@release?.toString() == releaseNum && previous.isFile()) {
            moveReplacing(previous, actual)
            document = parse(actual)
        }

        replacements.description = makeDescription(getChanges(releaseNotesActual))
        replacements.fileInfo = createFileInfo(releaseNum, getFiles(distributionFolder))
        Node newVersion = new XmlParser(false, true).parseText(TEMPLATE.make(replacements).toString())
        document.children().add(1, newVersion)

        temp.setText(XmlUtil.serialize(document), 'UTF-8')
        if (actual.exists()) moveReplacing(actual, previous)
        moveReplacing(temp, actual)
        return 0
    }
}
