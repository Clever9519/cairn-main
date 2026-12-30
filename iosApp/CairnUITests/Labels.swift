/*
 * Every word of the app that the click-through looks for, one to a line: `static let name = "words"`.
 * `IosClickThroughSourceTest` (JVM) reads this file as text and holds each one against the app's own words, so a renamed
 * button fails there, in seconds, and not on the Mac. No other file here names a button of the app itself.
 */
enum L {
    // ---- First run ----
    static let welcome1 = "An encrypted vault with its own camera"
    static let welcome2 = "Encrypted the moment you save it"
    static let welcome3 = "Even we can't open it"
    static let welcome4 = "Forced to open it? Use the other PIN"
    static let welcome5 = "Find anything in your vault"
    static let welcome6 = "Lose your phone, not your photos"
    static let skip = "Skip"
    static let goOn = "Continue"
    static let createVault = "Create My Vault"
    static let haveBackup = "I Already Have a Backup"
    static let restoreTitle = "Restore"
    static let how = "How It Works in Detail"
    static let checkAgain = "Check Again"
    static let choosePin = "Choose a PIN"
    static let onceMore = "Once More"
    static let useAnyway = "Use This Anyway"
    static let showWords = "Show the Words"
    static let wroteDown = "I Wrote Them Down"
    static let keepInApp = "Keep Them in the App"
    static let firstCamera = "Vault ready. Take your first private photo."

    // ---- The pad and the unlock screen ----
    static let ok = "OK"
    static let back = "Back"
    static let enterPin = "Enter your PIN"
    static let usePattern = "Use Pattern"
    static let usePin = "Use PIN"
    static let forgotPin = "Forgot PIN?"
    static let resetTitle = "Reset with your recovery words"

    // ---- Everywhere ----
    static let photos = "Photos"
    static let audio = "Audio"
    static let files = "Files"
    static let notes = "Notes"
    static let search = "Search"
    static let vault = "Vault"
    static let more = "More"
    static let lock = "Lock"
    static let close = "Close"
    static let done = "Done"
    static let cancel = "Cancel"
    static let save = "Save"
    static let delete = "Delete"
    static let undo = "Undo"
    static let share = "Share"
    static let info = "Info"
    static let select = "Select"
    static let selectAll = "Select All"
    static let selectNone = "Select None"
    static let selectItems = "Select Items"
    static let oneSelected = "1 Selected"
    static let sort = "Sort"
    static let create = "Create"
    static let nothingMatches = "Nothing matches"
    static let recentlyDeleted = "Recently Deleted"

    // ---- Photos ----
    static let importPhotos = "Import"
    static let camera = "Camera"
    static let emptyVault = "Nothing here yet"
    static let getStarted = "Get Started"
    static let onePhoto = "Photo"
    static let oneVideo = "Video"
    static let originals = "Your originals are still in Photos. Delete them there if you want them only in the vault."
    static let show = "Show"
    static let zoomIn = "Zoom In"
    static let zoomOut = "Zoom Out"
    static let dates = "Dates"
    static let newAlbum = "New Album"
    static let albumName = "Album name"
    static let emptyAlbum = "Nothing in this album yet"
    static let addToAlbum = "Add to Album"
    static let memory = "Memory: "
    static let pause = "Pause"
    static let play = "Play"
    static let cameraSettings = "Camera Settings"

    // ---- A photo, open ----
    static let favourite = "Favourite"
    static let unfavourite = "Remove From Favourites"
    static let edit = "Edit"
    static let rotate = "Rotate"
    static let reset = "Reset"
    static let cover = "Cover"
    static let discard = "Discard"
    static let slideshow = "Slideshow"
    static let saveToDevice = "Save to Device"
    static let autoDelete = "Auto-delete"
    static let shareOne = "Share this photo?"

    // ---- Audio ----
    static let record = "Record"
    static let addSounds = "Add Sound Files"
    static let noRecordings = "No recordings yet"
    static let newRecording = "New Recording"
    static let name = "Name"
    static let stopAndSave = "Stop and Save"
    static let addNote = "Add a Note"

    // ---- Files ----
    static let docScan = "Doc Scan"
    static let addFiles = "Add Files From This Phone"
    static let newFolder = "New Folder"
    static let folderName = "Folder name"

    // ---- Notes ----
    static let newNote = "New Note"
    static let newChecklist = "New Checklist"
    static let noNotes = "No notes yet"
    static let journal = "Journal"
    static let today = "Today"
    static let noteTitle = "Title"
    static let noteText = "Note"
    static let addItem = "Add Item"
    static let item = "Item"
    static let attach = "Attach"
    static let saveAndClose = "Save and Close"

    // ---- The Vault page ----
    static let backup = "Backup and Recovery"
    static let howBackupsWork = "How Backups Work"
    static let lockPage = "Unlock and Lock"
    static let changePin = "Change PIN"
    static let privacy = "Decoy and Duress"
    static let storage = "Storage"
    static let findDuplicates = "Find Duplicates"
    static let checkAgainDuplicates = "Check Again"
    static let findSimilar = "Find Similar Photos"
    static let history = "Unlock History"
    static let about = "About Security"
    static let help = "Help and Privacy"
    static let policy = "Privacy Policy"
    static let licences = "Licences"

    // ---- Smart Search: never its "turn on", which downloads ----
    static let smart = "Smart Search"
    static let smartIntro = "Find anything in your vault"
    static let smartChoose = "Choose in Settings"
    static let smartWhere = "Where They Show"
    static let smartDownloads = "Downloads"
    static let smartFound = "Delete What Was Found"
    static let categories = "Categories"
    static let people = "People"

    // ---- Decoy and duress ----
    static let decoyRow = "Decoy Vault"
    static let decoyTitle = "A Decoy Vault"
    static let decoyBegin = "Set Up a Decoy"
    static let decoyKind = "How Will the Decoy Unlock?"
    static let kindPin = "PIN"
    static let decoyPin = "Choose the Decoy's PIN"
    static let decoyReady = "Your Decoy Is Ready"
    static let openDecoy = "Lock and Open the Decoy"
    static let duressRow = "Duress PIN"
    static let duressIntro = "A Duress PIN Erases This Vault"
}

/// Apple's own words, on parts the app does not draw. From memory (nobody here can open a simulator), so each has
/// several to try, and what the picker really said is written to the results when none is there.
enum Apple {
    static let add = ["Add", "Done", "Choose"]
    static let cancel = ["Cancel", "Close"]
    static let allow = ["Allow", "OK", "Allow While Using App", "Continue"]
    static let closeSheet = ["Close", "close", "Done"]
    static let back = ["BackButton", "Back"]
}
