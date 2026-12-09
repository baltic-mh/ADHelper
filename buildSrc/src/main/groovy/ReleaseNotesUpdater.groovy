/**
 * Created on 07.11.2016
 * by <a href="mailto:mhw@teambaltic.de">Mathias-H.&nbsp;Weber&nbsp;(MW)</a>
 *
 * Coole Software - Mein Beitrag im Kampf gegen die Klimaerwärmung!
 *
 * Copyright (C) 2016 TeamBaltic
 */
//#############################################################################
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate

//########################################################################
/**
 * Liest den Inhalt der Datei 'ReleaseNotes-actual.txt' und fügt ihn an den
 * Anfang der Datei 'ReleaseNotes.txt' ein. Als erste Zeile wird die
 * ReleaseNummer, die Version und das Datum vorangestellt.
 * Kommentare aus der eingelesenen Datei werden ignoriert.
 */
class ReleaseNotesUpdater {
    private static final String SEP_LINE = '=' * 80
    private static final String NL = System.lineSeparator()

    String version
    String releaseNum
    File releaseNotesActual
    File releaseNotes

    ReleaseNotesUpdater(Map props) {
        version = props.version?.toString()
        releaseNum = props.releaseNum?.toString()
        releaseNotes = props.releaseNotes as File
        releaseNotesActual = props.releaseNotesActual as File
        if (!version || !releaseNum || !releaseNotes || !releaseNotesActual) {
            throw new IllegalArgumentException('version, releaseNum und beide Dateipfade sind erforderlich.')
        }
    }

    boolean isReleaseNotesActualFileUptodate() {
        if (!releaseNotesActual.isFile()) throw new FileNotFoundException("Datei nicht gefunden: ${releaseNotesActual}")
        def found = releaseNotesActual.readLines('UTF-8').findResult { line ->
            def m = line =~ /^\\/\\/RELEASE:\\s*(\\d+)/
            m.find() ? m.group(1) : null
        }
        found == releaseNum
    }

    boolean isReleaseNotesFileUptodate() {
        if (!releaseNotes.isFile()) throw new FileNotFoundException("Datei nicht gefunden: ${releaseNotes}")
        def found = releaseNotes.readLines('UTF-8').findResult { line ->
            def m = line =~ /^Release:\\s*(\\d+)\\s+/
            m.find() ? m.group(1) : null
        }
        found == releaseNum
    }

    private static void moveReplacing(File source, File target) {
        try {
            Files.move(source.toPath(), target.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private void writeNewReleaseNotesFile(String text) {
        File parent = releaseNotes.absoluteFile.parentFile
        if (!parent.exists() && !parent.mkdirs()) throw new IOException("Verzeichnis kann nicht angelegt werden: ${parent}")
        String name = releaseNotes.name
        int dot = name.lastIndexOf('.')
        String base = dot > 0 ? name.substring(0, dot) : name
        String ext = dot > 0 ? name.substring(dot) : ''
        File temp = new File(parent, "${base}-new${ext}")
        File previous = new File(parent, "${base}-previous${ext}")
        temp.setText(text, 'UTF-8')
        if (releaseNotes.exists()) moveReplacing(releaseNotes, previous)
        moveReplacing(temp, releaseNotes)
    }

    int process() {
        if (isReleaseNotesFileUptodate()) {
            println "Datei '${releaseNotes}' enthält bereits Release '${releaseNum}'."
            return -1
        }
        if (!isReleaseNotesActualFileUptodate()) {
            println "Datei '${releaseNotesActual}' enthält keinen Eintrag für Release '${releaseNum}'."
            return -1
        }

        StringBuilder text = new StringBuilder()
        text.append(SEP_LINE).append(NL)
        text.append("Release: ${releaseNum}\tVersion: ${version}\tDatum: ${LocalDate.now()}").append(NL)
        releaseNotesActual.eachLine('UTF-8') { line ->
            if (!line.startsWith('#') && !line.startsWith('//')) text.append(line).append(NL)
        }
        text.append(releaseNotes.getText('UTF-8'))
        writeNewReleaseNotesFile(text.toString())
        return 0
    }
}
