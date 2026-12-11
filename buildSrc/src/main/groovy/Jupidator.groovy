import groovy.xml.MarkupBuilder
import groovy.xml.XmlParser
import groovy.xml.XmlUtil

import java.io.BufferedOutputStream
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.stream.Stream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Aktualisiert die Jupidator-Update-Datei.
 *
 * Die bestehende Versionshistorie bleibt erhalten. Die vorherige XML-Datei
 * wird als releases-previous.xml gesichert. Ein erneuter Lauf für dieselbe
 * Release-Nummer baut die neue XML-Datei erneut auf Basis dieser Sicherung auf.
 *
 * Die Windows-Java-Runtime wird als versionsgebundenes ZIP-Paket ausgeliefert.
 * Jede ADHelper-Version erhält einen eigenen Runtime-Ordner. Dadurch muss ein
 * laufender Jupidator-Deployer nicht die Java-Executable überschreiben, mit der
 * er selbst gestartet wurde.
 */
class Jupidator {
    String version
    String releaseNum
    String distributionFolder
    String distributionFolderRoot
    String basename = 'releases'
    String filename = 'releases.xml'
    File releaseNotesActual

    Jupidator() {}

    Jupidator(Map props) {
        props.each { key, value ->
            if (this.hasProperty(key.toString())) {
                this."${key}" = (key in ['distributionFolder', 'distributionFolderRoot']
                    ? value.toString()
                    : value)
            }
        }
        validateConfiguration()
    }

    private void validateConfiguration() {
        if (!version || !releaseNum || !distributionFolder ||
            !distributionFolderRoot || !basename || !filename || !releaseNotesActual) {
            throw new IllegalArgumentException('Unvollständige Jupidator-Konfiguration.')
        }
    }

    private String getRuntimeDirectoryName() {
        "runtime-${releaseNum}"
    }

    private static Node parseXml(File source) {
        if (!source.isFile()) {
            throw new FileNotFoundException("Jupidator-XML nicht gefunden: ${source}")
        }
        new XmlParser(false, true).parse(source)
    }

    private List<Map<String, String>> getChanges(File source) {
        if (!source.isFile()) {
            throw new FileNotFoundException("Release-Notizen nicht gefunden: ${source}")
        }

        List<Map<String, String>> changes = []
        Map<String, String> current = null

        source.eachLine('UTF-8') { line ->
            String trimmed = line.replace('\uFEFF', '').trim()
            if (!trimmed || trimmed.startsWith('#') || trimmed.startsWith('//')) {
                return
            }

            int splitAt = line.indexOf(']')
            if (splitAt >= 0 && line.substring(0, splitAt).contains('[')) {
                if (current != null) {
                    changes << current
                }
                current = [
                    type: line.substring(0, splitAt).replace('[', '').trim(),
                    text: line.substring(splitAt + 1).trim()
                ]
            } else if (current != null) {
                current.text += '\n' + line.trim()
            } else {
                current = [type: '', text: line.trim()]
            }
        }

        if (current != null) {
            changes << current
        }
        changes
    }

    /**
     * Liefert HTML als Textinhalt des XML-Elements <description>.
     * XmlUtil.serialize übernimmt anschließend genau eine XML-Escapierung.
     */
    private String makeDescription(List<Map<String, String>> changes) {
        StringWriter writer = new StringWriter()
        MarkupBuilder builder = new MarkupBuilder(writer)
        builder.dl {
            changes.each { change ->
                dt {
                    b(change.type)
                    dd(change.text)
                }
            }
        }
        writer.toString()
    }

    /**
     * Erstellt runtime-<releaseNum>.zip mit der Ordnerstruktur
     * runtime-<releaseNum>/... im ZIP-Archiv.
     *
     * Jupidator erkennt ZIP-Dateien mit mehreren Dateieinträgen als Paket und
     * installiert deren Verzeichnisstruktur rekursiv unter ${APPHOME}.
     */
    private File createRuntimeArchive(File releaseFolder) {
        String runtimeDirectoryName = getRuntimeDirectoryName()
        File runtimeFolder = new File(releaseFolder, runtimeDirectoryName)
        File javaExecutable = new File(runtimeFolder, 'bin/java.exe')

        if (!javaExecutable.isFile()) {
            throw new FileNotFoundException(
                "Die mitgelieferte Windows-Java-Runtime fehlt: ${javaExecutable}"
            )
        }

        File archive = new File(releaseFolder, "${runtimeDirectoryName}.zip")
        File temporaryArchive = new File(releaseFolder, "${runtimeDirectoryName}.zip.tmp")

        List<Path> runtimeFiles = []
        Stream<Path> pathStream = Files.walk(runtimeFolder.toPath())
        try {
            pathStream.filter { Path path -> Files.isRegularFile(path) }
                .forEach { Path path -> runtimeFiles.add(path) }
        } finally {
            pathStream.close()
        }
        runtimeFiles.sort { Path left, Path right -> left.toString() <=> right.toString() }

        if (runtimeFiles.size() < 2) {
            throw new IllegalStateException(
                "Die Runtime enthält unerwartet weniger als zwei Dateien: ${runtimeFolder}"
            )
        }

        ZipOutputStream zip = new ZipOutputStream(
            new BufferedOutputStream(new FileOutputStream(temporaryArchive))
        )
        try {
            try {
                runtimeFiles.each { Path path ->
                    String relativePath = runtimeFolder.toPath().relativize(path).toString()
                        .replace(File.separator, '/')
                    ZipEntry entry = new ZipEntry("${runtimeDirectoryName}/${relativePath}")
                    entry.setTime(Files.getLastModifiedTime(path).toMillis())
                    zip.putNextEntry(entry)
                    Files.copy(path, zip)
                    zip.closeEntry()
                }
            } finally {
                zip.close()
            }
        } catch (Exception ex) {
            temporaryArchive.delete()
            throw ex
        }

        moveReplacing(temporaryArchive, archive)
        println "Java-Runtime paketiert: ${archive} (${archive.length()} Bytes)"
        archive
    }

    private List<File> getDistributionFiles() {
        File folder = new File(distributionFolder)
        if (!folder.isDirectory()) {
            throw new FileNotFoundException("Release-Verzeichnis nicht gefunden: ${folder}")
        }

        // Das Runtime-ZIP wird aus dem versionierten Runtime-Ordner erzeugt.
        createRuntimeArchive(folder)

        List<File> files = (folder.listFiles() ?: [])
            .findAll { it.isFile() }
            .sort { it.name }

        if (files.isEmpty()) {
            throw new IllegalStateException("Release-Verzeichnis ist leer: ${folder}")
        }
        if (!files.any { it.name.toLowerCase(Locale.ROOT).endsWith('.exe') }) {
            throw new IllegalStateException("Im Release-Verzeichnis fehlt die Windows-EXE: ${folder}")
        }
        if (!files.any { it.name == "${getRuntimeDirectoryName()}.zip" }) {
            throw new IllegalStateException("Das Runtime-ZIP fehlt im Release-Verzeichnis: ${folder}")
        }
        files
    }

    private Node createVersionNode(List<File> files) {
        Node versionNode = new Node(null, 'version', [
            release: releaseNum,
            version: version
        ])

        new Node(versionNode, 'description', makeDescription(getChanges(releaseNotesActual)))
        Node archNode = new Node(versionNode, 'arch')

        String runtimeDirectoryName = getRuntimeDirectoryName()
        String runtimeArchiveName = "${runtimeDirectoryName}.zip"

        files.each { File item ->
            if (item.name == runtimeArchiveName) {
                // name ohne .zip: Jupidator ergänzt die Endung über compress="zip".
                // Der ZIP-Inhalt enthält runtime-<releaseNum>/ als obersten Ordner.
                new Node(archNode, 'file', [
                    destdir: '${APPHOME}',
                    name: runtimeDirectoryName,
                    size: item.length().toString(),
                    sourcedir: releaseNum,
                    compress: 'zip'
                ])
            } else {
                String destination = item.name.toLowerCase(Locale.ROOT).endsWith('.exe')
                    ? '${APPHOME}'
                    : '${APPHOME}\\misc'

                new Node(archNode, 'file', [
                    destdir: destination,
                    name: item.name,
                    size: item.length().toString(),
                    sourcedir: releaseNum
                ])
            }
        }

        versionNode
    }

    private static void moveReplacing(File source, File target) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    int process() {
        validateConfiguration()

        File root = new File(distributionFolderRoot)
        if (!root.exists() && !root.mkdirs()) {
            throw new IOException("Verzeichnis kann nicht angelegt werden: ${root}")
        }

        File actual = new File(root, filename)
        File previous = new File(root, "${basename}-previous.xml")
        File temp = new File(root, "${basename}-new.xml")

        Node currentDocument = parseXml(actual)
        List<Node> currentVersions = currentDocument.children().findAll {
            it instanceof Node && it.name() == 'version'
        } as List<Node>

        String currentTopRelease = currentVersions
            ? currentVersions[0].attribute('release')?.toString()
            : null

        if (currentTopRelease == releaseNum && !previous.isFile()) {
            println "Jupidator enthält Release ${releaseNum} bereits; keine Änderung erforderlich."
            return 0
        }

        // Bei einem Wiederholungslauf wird die vor dem ersten Lauf gesicherte
        // XML-Datei als Ausgangsbasis verwendet, damit keine doppelte Version entsteht.
        File sourceXml = (currentTopRelease == releaseNum && previous.isFile())
            ? previous
            : actual

        Node document = parseXml(sourceXml)
        List<Node> baseVersions = document.children().findAll {
            it instanceof Node && it.name() == 'version'
        } as List<Node>

        if (baseVersions.any { it.attribute('release')?.toString() == releaseNum }) {
            throw new IllegalStateException(
                "Release ${releaseNum} ist bereits in der Versionshistorie enthalten, aber nicht als oberster Eintrag."
            )
        }

        List<File> files = getDistributionFiles()
        Node newVersion = createVersionNode(files)

        int firstVersionIndex = document.children().findIndexOf {
            it instanceof Node && it.name() == 'version'
        }
        int insertIndex = firstVersionIndex >= 0 ? firstVersionIndex : document.children().size()
        document.children().add(insertIndex, newVersion)

        temp.setText(XmlUtil.serialize(document), 'UTF-8')

        if (sourceXml == actual && actual.exists()) {
            moveReplacing(actual, previous)
        }
        moveReplacing(temp, actual)

        println "Jupidator aktualisiert: ${actual} (Release ${releaseNum}, ${version})"
        return 0
    }
}
