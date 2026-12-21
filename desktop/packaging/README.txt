Img-to-SVG for Windows (x64) - portable edition
========================================================================

Img-to-SVG turns flat-color illustrations (PNG, JPEG or WebP) into layered
SVG and DXF artwork for laser cutting, vinyl and print: one solid backing
silhouette plus a stack of editable color layers.

RUNNING
  1. Extract the whole ZIP anywhere you can write, for example your desktop
     or a USB drive. Keep the Img-to-SVG folder together: Img-to-SVG.exe needs
     the app\ and runtime\ folders next to it.
  2. Double-click Img-to-SVG.exe.

  No installation, administrator rights, Java or internet connection are
  needed. The Java runtime the app uses is inside runtime\.
  Windows SmartScreen may warn the first time because the executable is not
  code-signed; choose "More info" > "Run anyway" if you trust this copy.

YOUR DATA
  Projects, settings and the log are kept in
      %LOCALAPPDATA%\Img-to-SVG
  To keep everything next to the app instead (fully portable), start it with
      Img-to-SVG.exe --data-dir .\data
  or set the IMG_TO_SVG_DATA_DIR environment variable.
  Deleting the Img-to-SVG folder removes the app; delete the data folder too
  to remove your projects.

PROJECTS ON OTHER DEVICES
  File > Save project as package (.imgsvg)... writes one validated file that
  File > Import project... opens on another PC. Project folders can be saved
  and imported the same way. The project format is shared with the Img-to-SVG
  Android app, so a project folder copied from a phone opens here as well.

KEYBOARD
  Press F1 inside the app for the full shortcut list. The most used:
    Ctrl+O new from image    Ctrl+Enter convert    Ctrl+E export
    Ctrl+Z / Ctrl+Y undo / redo    1-5 view modes    H hide layer
    Mouse wheel zoom    drag to pan    Ctrl+0 fit

CHECKING AN INSTALLATION
  Img-to-SVG.exe --self-check <report-folder>
  decodes, converts, saves and exports test images with the bundled runtime
  and writes self-check.txt into the report folder (exit code 0 = passed).

LICENSES
  See THIRD-PARTY-NOTICES.txt and runtime\legal\.
