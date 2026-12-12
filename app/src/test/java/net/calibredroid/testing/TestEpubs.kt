package net.calibredroid.testing

/** EPUBs with the parts the editing features work on: nav, NCX, CSS, fonts, images, headings. */
object TestEpubs {
    val PNG = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3)

    private const val CONTAINER = """<?xml version="1.0"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>"""

    fun epub3(): ByteArray = TestBooks.zip(
        "mimetype" to "application/epub+zip".toByteArray(),
        "META-INF/container.xml" to CONTAINER.toByteArray(),
        "OEBPS/content.opf" to """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid" prefix="calibre: https://calibre-ebook.com">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="uid">urn:uuid:abcd</dc:identifier>
    <dc:title>Old Title</dc:title>
    <dc:creator id="a1">Old Author</dc:creator>
    <meta refines="#a1" property="role" scheme="marc:relators">aut</meta>
    <dc:creator id="i1">Ann Illustrator</dc:creator>
    <meta refines="#i1" property="role" scheme="marc:relators">ill</meta>
    <dc:language>en</dc:language>
    <meta property="belongs-to-collection" id="c1">Old Series</meta>
    <meta refines="#c1" property="group-position">2</meta>
    <meta property="dcterms:modified">2020-01-01T00:00:00Z</meta>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
    <item id="css" href="styles/main.css" media-type="text/css"/>
    <item id="unusedcss" href="styles/unused.css" media-type="text/css"/>
    <item id="font" href="fonts/Serif.ttf" media-type="font/ttf"/>
    <item id="oldfont" href="fonts/Old.otf" media-type="font/otf"/>
    <item id="img" href="images/map.png" media-type="image/png"/>
    <item id="stray" href="images/stray.png" media-type="image/png"/>
    <item id="cover" href="images/cover.png" media-type="image/png" properties="cover-image"/>
    <item id="ch1" href="text/chapter 1.xhtml" media-type="application/xhtml+xml"/>
    <item id="ch2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
  </manifest>
  <spine toc="ncx"><itemref idref="ch1"/><itemref idref="ch2"/></spine>
</package>""".toByteArray(),
        "OEBPS/nav.xhtml" to """<?xml version="1.0" encoding="utf-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
<head><title>Contents</title></head>
<body><nav epub:type="toc"><h1>Contents</h1><ol>
  <li><a href="text/chapter%201.xhtml">Chapter&nbsp;One</a>
    <ol><li><a href="text/chapter%201.xhtml#s1">A section</a></li></ol></li>
  <li><a href="text/ch2.xhtml">Chapter Two</a></li>
</ol></nav></body></html>""".toByteArray(),
        "OEBPS/toc.ncx" to """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE ncx PUBLIC "-//NISO//DTD ncx 2005-1//EN" "http://www.daisy.org/z3986/2005/ncx-2005-1.dtd">
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
  <head><meta name="dtb:uid" content="urn:uuid:abcd"/><meta name="dtb:depth" content="1"/></head>
  <docTitle><text>Old Title</text></docTitle>
  <navMap>
    <navPoint id="p1" playOrder="1"><navLabel><text>Chapter One</text></navLabel><content src="text/chapter%201.xhtml"/></navPoint>
    <navPoint id="p2" playOrder="2"><navLabel><text>Chapter Two</text></navLabel><content src="text/ch2.xhtml"/></navPoint>
  </navMap>
</ncx>""".toByteArray(),
        "OEBPS/styles/main.css" to """@charset "utf-8";
@font-face { font-family: "Serif"; src: url(../fonts/Serif.ttf); }
/* a comment { with braces } */
body { font-family: "Serif", serif; }
p.first, p.never-used { text-indent: 0; }
.ghost { color: red; }
#nothere, h2 { margin: 1em; }
div.note > span.label:not(.ghost) { font-weight: bold; }
a[href="x{y}"] { color: blue; }
@media print { .ghost { display: none; } }
@media screen { .first { color: black; } }
""".toByteArray(),
        "OEBPS/styles/unused.css" to ".x { color: green; }".toByteArray(),
        "OEBPS/fonts/Serif.ttf" to byteArrayOf(0, 1, 0, 0),
        "OEBPS/fonts/Old.otf" to byteArrayOf(0, 1, 0, 1),
        "OEBPS/images/map.png" to PNG,
        "OEBPS/images/stray.png" to PNG,
        "OEBPS/images/cover.png" to PNG,
        "OEBPS/text/chapter 1.xhtml" to """<?xml version="1.0" encoding="utf-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml">
<head><title>Chapter One</title><link rel="stylesheet" type="text/css" href="../styles/main.css"/></head>
<body>
<h1 class="chapter">Chapter One</h1>
<p class="first">"Hello," she said -- it's the '90s... Isn't it?</p>
<h2 id="s1">A section</h2>
<p>He said "it's 'fine'" and left.&nbsp;<img src="../images/map.png" alt="map"/></p>
<pre>"keep" -- this</pre>
<div class="note"><span class="label">Note</span> <a href="ch2.xhtml#end">next</a></div>
</body></html>""".toByteArray(),
        "OEBPS/text/ch2.xhtml" to """<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml">
<head><title>Two</title><link rel="stylesheet" href="../styles/main.css"/></head>
<body><h1>Chapter <i>Two</i></h1><h3>Deep &amp; low</h3><p id="end">The end. <a href="chapter%201.xhtml#s1">back</a></p></body></html>""".toByteArray(),
    )
}
