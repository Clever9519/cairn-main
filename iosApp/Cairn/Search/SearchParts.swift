import Shared

/// The Search session's parts, each with a watch of its own for the pages that take one. The tabs' view makes them with
/// the session and closes them with it: a change of tab keeps them, and a lock ends them also while another tab is up. A
/// watch left open would keep its part, and the names in it, for as long as the app runs.
@MainActor
final class SearchParts {
    let results: SessionBox<IosSearch>
    /// The actions on what was found: one for the viewer, the rows and what is chosen.
    let found: SessionBox<IosFound>
    let files: SessionBox<IosFilesTab>
    let notes: SessionBox<IosNotesTab>
    let audio: SessionBox<IosAudioTab>
    /// The Photos tab's viewer, actions, Add to Album and corrections, over what was found.
    let photos: SessionBox<IosPhotosTab>
    let fix: SessionBox<IosCorrections>?

    init(_ session: IosSearchTab) {
        let search: IosSearch = session.search
        let actions: IosFound = session.found
        let fileTab: IosFilesTab = session.files
        let noteTab: IosNotesTab = session.notes
        let audioTab: IosAudioTab = session.audio
        let photoTab: IosPhotosTab = session.photos
        // Only the watches end here: the session closes its parts itself.
        results = SessionBox(search, read: { search.watched() }, close: {})
        found = SessionBox(actions, read: { actions.watched() }, close: {})
        files = SessionBox(fileTab, read: { fileTab.watched() }, close: {})
        notes = SessionBox(noteTab, read: { noteTab.watched() }, close: {})
        audio = SessionBox(audioTab, read: { audioTab.watched() }, close: {})
        photos = SessionBox(photoTab, read: { photoTab.watched() }, close: {})
        if let made = photoTab.openCorrections() {
            fix = SessionBox(made, read: { made.watched() }, close: {})
        } else {
            fix = nil
        }
    }

    func close() {
        results.close()
        found.close()
        files.close()
        notes.close()
        audio.close()
        photos.close()
        fix?.close()
    }
}
