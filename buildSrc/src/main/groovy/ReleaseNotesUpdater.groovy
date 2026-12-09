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
import java.util.regex.Pattern

/**
 * Fügt die aktuellen Release-Notizen mit Versionsnummer und Datum am Anfang
 * von RELEASENOTES.txt ein. Kommentarzeilen aus ReleaseNotes-actual.txt
 * werden nicht übernommen.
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
            throw new IllegalArgumentException(
                'version, releaseNum und beide Dateipfade sind erforderlich.'
            )
        }
    }


	private static String findReleaseNumber(File file, String regex) {
	    if (!file.isFile()) {
	        throw new FileNotFoundException("Datei nicht gefunden: ${file}")
	    }
	
	    def pattern = java.util.regex.Pattern.compile(regex)
	
	    return file.readLines('UTF-8').findResult { line ->
	        def matcher = pattern.matcher(line)
	        matcher.find() ? matcher.group(1) : null
	    }
	}
	
	boolean isReleaseNotesActualFileUptodate() {
	    return findReleaseNumber(
	        releaseNotesActual,
	        '^//RELEASE:\\s*(\\d+)\\s*$'
	    ) == releaseNum
	}
	
	boolean isReleaseNotesFileUptodate() {
	    return findReleaseNumber(
	        releaseNotes,
	        '^Release:\\s*(\\d+)\\s+'
	    ) == releaseNum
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

    private void writeNewReleaseNotesFile(String text) {
        File parent = releaseNotes.absoluteFile.parentFile
        if (!parent.exists() && !parent.mkdirs()) {
            throw new IOException("Verzeichnis kann nicht angelegt werden: ${parent}")
        }

        String name = releaseNotes.name
        int dot = name.lastIndexOf('.')
        String base = dot > 0 ? name.substring(0, dot) : name
        String ext = dot > 0 ? name.substring(dot) : ''
        File temp = new File(parent, "${base}-new${ext}")
        File previous = new File(parent, "${base}-previous${ext}")

        temp.setText(text, 'UTF-8')
        if (releaseNotes.exists()) {
            moveReplacing(releaseNotes, previous)
        }
        moveReplacing(temp, releaseNotes)
    }

    int process() {
        if (!releaseNotesActual.isFile()) {
            throw new FileNotFoundException("Datei nicht gefunden: ${releaseNotesActual}")
        }
        if (!releaseNotes.isFile()) {
            throw new FileNotFoundException("Datei nicht gefunden: ${releaseNotes}")
        }

        // Ein wiederholter Lauf desselben Releases ist erfolgreich und ändert nichts.
        if (isReleaseNotesFileUptodate()) {
            println "Datei '${releaseNotes}' enthält Release '${releaseNum}' bereits."
            return 0
        }

        if (!isReleaseNotesActualFileUptodate()) {
            throw new IllegalStateException(
                "Datei '${releaseNotesActual}' enthält nicht //RELEASE: ${releaseNum}."
            )
        }

        StringBuilder text = new StringBuilder()
        text.append(SEP_LINE).append(NL)
        text.append("Release: ${releaseNum}\tVersion: ${version}\tDatum: ${LocalDate.now()}").append(NL)

		releaseNotesActual.eachLine('UTF-8') { line ->
		    String cleanedLine = line.replace('\uFEFF', '')
		    String trimmedLine = cleanedLine.trim()
		
		    if (trimmedLine.startsWith('#') || trimmedLine.startsWith('//')) {
		        return
		    }
		
		    text.append(cleanedLine).append(NL)
		}
        text.append(releaseNotes.getText('UTF-8'))
        writeNewReleaseNotesFile(text.toString())

        println "Release Notes für ${version} (${releaseNum}) aktualisiert."
        return 0
    }
}
