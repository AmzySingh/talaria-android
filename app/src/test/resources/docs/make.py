"""Makes the sample files next to it (python-docx, openpyxl, xlsxwriter, python-pptx, odfpy, ebooklib, msoffcrypto-tool, reportlab, pillow): make.py FOLDER. Words that must never be sent start with SECRET."""
import sys, io, datetime, zipfile, os
D=sys.argv[1]+'/'
# ---- Word
import docx
from docx.oxml.ns import qn
from docx.oxml import OxmlElement, parse_xml
from docx.oxml.ns import nsdecls
d=docx.Document()
d.add_heading('Boiler service report',0); d.add_heading('What was found',1)
p=d.add_paragraph('The pressure was '); p.add_run('1.4 bar').bold=True; p.add_run(', which is fine — “good” even. Café.')
d.add_paragraph('Valve checked',style='List Bullet'); d.add_paragraph('Filter cleaned',style='List Bullet')
d.add_paragraph('Close the valve',style='List Number'); d.add_paragraph('Drain the tank',style='List Number')
t=d.add_table(rows=1,cols=3); t.rows[0].cells[0].text='Part'; t.rows[0].cells[1].text='Price'; t.rows[0].cells[2].text='Note'
r=t.add_row().cells; r[0].text='Pump'; r[1].text='£120.00'; r[2].text='two years\nguarantee'
p=d.add_paragraph('Agreed price: '); 
p._p.append(parse_xml('<w:del %s w:id="1" w:author="A" w:date="2026-01-01T00:00:00Z"><w:r><w:delText>£999 SECRETDELETED</w:delText></w:r></w:del>'%nsdecls('w')))
p._p.append(parse_xml('<w:ins %s w:id="2" w:author="A" w:date="2026-01-01T00:00:00Z"><w:r><w:t>£250</w:t></w:r></w:ins>'%nsdecls('w')))
r=d.add_paragraph('Seen. ').add_run('SECRETHIDDEN'); r.font.hidden=True
# clause numbers of a contract
n=d.part.numbering_part.element
n.insert(0,parse_xml('''<w:abstractNum %s w:abstractNumId="77"><w:multiLevelType w:val="multilevel"/>
<w:lvl w:ilvl="0"><w:start w:val="4"/><w:numFmt w:val="decimal"/><w:lvlText w:val="%%1."/></w:lvl><w:lvl w:ilvl="1"><w:start w:val="1"/><w:numFmt w:val="decimal"/><w:lvlText w:val="%%1.%%2"/></w:lvl>
<w:lvl w:ilvl="2"><w:start w:val="1"/><w:numFmt w:val="lowerLetter"/><w:lvlText w:val="(%%3)"/></w:lvl></w:abstractNum>'''%nsdecls('w')))
n.append(parse_xml('<w:num %s w:numId="77"><w:abstractNumId w:val="77"/></w:num>'%nsdecls('w')))
for lvl,s in [(0,'Payment'),(1,'Within 30 days'),(1,'Late payment'),(2,'costs interest'),(2,'and a fee'),(0,'Ending')]:
    p=d.add_paragraph(s); pr=p._p.get_or_add_pPr(); pr.append(parse_xml('<w:numPr %s><w:ilvl w:val="%d"/><w:numId w:val="77"/></w:numPr>'%(nsdecls('w'),lvl)))
# a text box, twice in the file as Word writes it, and a tab stop that is no tab
p=d.add_paragraph(); p.paragraph_format.tab_stops.add_tab_stop(docx.shared.Cm(3)); p.add_run('After the box')
p._p.append(parse_xml('''<w:r %s xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006" xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape" xmlns:v="urn:schemas-microsoft-com:vml"><mc:AlternateContent><mc:Choice Requires="wps"><w:drawing><wps:wsp><wps:txbx><w:txbxContent><w:p><w:r><w:t>In a box</w:t></w:r></w:p></w:txbxContent></wps:txbx></wps:wsp></w:drawing></mc:Choice><mc:Fallback><w:pict><v:textbox><w:txbxContent><w:p><w:r><w:t>In a box</w:t></w:r></w:p></w:txbxContent></v:textbox></w:pict></mc:Fallback></mc:AlternateContent></w:r>'''%nsdecls('w')))
d.sections[0].header.paragraphs[0].text='Private and confidential'
c=d.add_paragraph('Last line with a remark'); d.add_comment(c.runs,text='SECRETCOMMENT',author='B')
d.save(D+'report.docx')
# ---- Excel
import xlsxwriter
w=xlsxwriter.Workbook(D+'budget.xlsx'); s=w.add_worksheet('Budget'); 
f=lambda x: w.add_format({'num_format':x})
s.write_row(0,0,['Item','Paid on','Amount','Share','Exact','At','Took'])
s.write(1,0,'Rent, March'); s.write_datetime(1,1,datetime.datetime(2026,3,1),f('d mmm yyyy')); s.write(1,2,1234.5,f('[$£-809]#,##0.00')); s.write(1,3,0.125,f('0.0%')); s.write(1,4,0.1+0.2); s.write_datetime(1,5,datetime.datetime(2026,3,1,14,30),f('dd/mm/yyyy hh:mm')); s.write(1,6,1.5,f('[h]:mm:ss'))
s.write(2,0,'Refund'); s.write_datetime(2,1,datetime.datetime(1900,2,1),f('dd/mm/yy')); s.write(2,2,-20,f('_-* #,##0.00_-;-* #,##0.00_-;_-* "-"??_-;_-@_-')); s.write(2,3,0,f('_-* #,##0.00_-;-* #,##0.00_-;_-* "-"??_-;_-@_-')); s.write_boolean(2,4,True); s.write(2,5,1234567.891,f('#,##0')); s.write(2,6,3,f('0" pcs"'))
s.write_formula(4,2,'=SUM(C2:C3)',f('0.00'),1214.5); s.write(5,0,'SECRETROW'); s.set_row(5,None,None,{'hidden':True}); s.write(1,8,'SECRETCOLUMN'); s.set_column(8,8,None,None,{'hidden':True})
h=w.add_worksheet('Costs'); h.write(0,0,'SECRETSHEET'); h.hide(); e=w.add_worksheet('Empty'); s2=w.add_worksheet('Plan & more'); s2.write(0,1,'x < y'); ch=w.add_chartsheet('Graph'); c=w.add_chart({'type':'line'}); c.add_series({'values':'=Budget!$C$2:$C$3'}); ch.set_chart(c)
s.write_comment('A1','SECRETCOMMENT'); w.close()
import openpyxl
b=openpyxl.Workbook(); a=b.active; a['A1']=2; a['A2']=3; a['A3']='=A1*A2'; a['B1']=datetime.date(2026,12,23); a['B2']=datetime.time(9,5); b.save(D+'formulas.xlsx')
# ---- PowerPoint
import pptx
from pptx.util import Inches
q=pptx.Presentation(); s=q.slides.add_slide(q.slide_layouts[1]); s.shapes.title.text='Second in the file, first shown'; tf=s.placeholders[1].text_frame; tf.text='One'; pp=tf.add_paragraph(); pp.text='Deeper'; pp.level=1; s.notes_slide.notes_text_frame.text='Say hello'
s=q.slides.add_slide(q.slide_layouts[6]); s=q.slides.add_slide(q.slide_layouts[5]); s.shapes.title.text='SECRETSLIDE'; s._element.set('show','0')
s=q.slides.add_slide(q.slide_layouts[5]); s.shapes.title.text='Figures'; t=s.shapes.add_table(2,2,Inches(1),Inches(2),Inches(4),Inches(1)).table; t.cell(0,0).text='Year'; t.cell(0,1).text='Sold'; t.cell(1,0).text='2026'; t.cell(1,1).text='12'
bx=s.shapes.add_textbox(Inches(1),Inches(4),Inches(2),Inches(1)); bx.text_frame.text='SECRETSHAPE'; bx._element.nvSpPr.cNvPr.set('hidden','1')
s=q.slides.add_slide(q.slide_layouts[5]); s.shapes.title.text='Moved to the front'
l=q.slides._sldIdLst; x=l[-1]; l.remove(x); l.insert(0,x); q.save(D+'talk.pptx')
# ---- OpenDocument
from odf.opendocument import OpenDocumentText, OpenDocumentSpreadsheet, OpenDocumentPresentation
from odf import text, table, style, draw, office, presentation, dc
o=OpenDocumentText(); hs=style.Style(name='Hid',family='text'); hs.addElement(style.TextProperties(display='none')); o.automaticstyles.addElement(hs)
ls=text.ListStyle(name='Num'); ls.addElement(text.ListLevelStyleNumber(level=1,numformat='1',numsuffix='.')); ls.addElement(text.ListLevelStyleNumber(level=2,numformat='a',numsuffix=')')); o.automaticstyles.addElement(ls)
o.text.addElement(text.H(outlinelevel=1,text='Garden plan')); p=text.P(text='Plant'); p.addElement(text.S(c=2)); p.addText('beans.'); p.addElement(text.Span(stylename=hs,text='SECRETHIDDEN')); 
nn=text.Note(noteclass='footnote'); nn.addElement(text.NoteCitation(text='1')); nb=text.NoteBody(); nb.addElement(text.P(text='In May')); nn.addElement(nb); p.addElement(nn); o.text.addElement(p)
L=text.List(stylename=ls); 
for a in ['Dig','Sow']:
    i=text.ListItem(); i.addElement(text.P(text=a)); L.addElement(i)
sub=text.List(); i2=text.ListItem(); i2.addElement(text.P(text='Beans')); sub.addElement(i2); i.addElement(sub); i=text.ListItem(); i.addElement(text.P(text='Water')); L.addElement(i); o.text.addElement(L)
T=table.Table(name='T'); 
for row in [['Bed','Crop'],['1','Beans']]:
    R=table.TableRow()
    for v in row: C=table.TableCell(); C.addElement(text.P(text=v)); R.addElement(C)
    T.addElement(R)
o.text.addElement(T); o.save(D+'plan.odt')
o=OpenDocumentSpreadsheet(); hs=style.Style(name='Away',family='table'); hs.addElement(style.TableProperties(display='false')); o.automaticstyles.addElement(hs)
def sheet(name,rows,**k):
    T=table.Table(name=name,**k); T.addElement(table.TableColumn(numbercolumnsrepeated=3))
    for row in rows:
        R=table.TableRow()
        for v in row:
            if v is None: C=table.TableCell(numbercolumnsrepeated=2)
            else: C=table.TableCell(); C.addElement(text.P(text=v))
            R.addElement(C)
        R.addElement(table.TableCell(numbercolumnsrepeated=16000)); T.addElement(R)
    T.addElement(table.TableRow(numberrowsrepeated=1000000)); return T
o.spreadsheet.addElement(sheet('Bills',[['Water','23/12/26','£12.50'],['Gas',None,'10%']])); o.spreadsheet.addElement(sheet('Old',[['SECRETSHEET']],stylename=hs)); o.save(D+'bills.ods')
o=OpenDocumentPresentation(); pl=style.PageLayout(name='PL'); o.automaticstyles.addElement(pl); m=style.MasterPage(name='M',pagelayoutname=pl); o.masterstyles.addElement(m)
hs=style.Style(name='dp',family='drawing-page'); hs.addElement(style.DrawingPageProperties(visibility='hidden')); o.automaticstyles.addElement(hs)
for n,(a,b,st) in enumerate([('Hello','First words',None),('SECRETSLIDE','x',hs),('Bye','Last words',None)]):
    pg=draw.Page(masterpagename=m,name='p%d'%n,**({'stylename':st} if st else {})); 
    for cl,tx in [('title',a),('outline',b)]:
        fr=draw.Frame(width='10cm',height='2cm',**{'class':cl} if 0 else {}); fr.setAttrNS('urn:oasis:names:tc:opendocument:xmlns:presentation:1.0','class',cl); bx=draw.TextBox(); bx.addElement(text.P(text=tx)); fr.addElement(bx); pg.addElement(fr)
    o.presentation.addElement(pg)
o.save(D+'talk.odp')
# ---- epub
from ebooklib import epub
b=epub.EpubBook(); b.set_identifier('x'); b.set_title('A small book'); b.set_language('en'); ch=[]
for i,(t,body) in enumerate([('The gate','<p>It was open &amp; wide.<br/>Nobody\n came.</p><ul><li>one</li><li>two</li></ul>'),('The road','<p>A long road&nbsp;— with a <em>bend</em>.</p><table><tr><th>Mile</th><th>Tree</th></tr><tr><td>1</td><td>Oak</td></tr></table>')]):
    c=epub.EpubHtml(title=t,file_name='text/ch%d.xhtml'%(i+1),lang='en'); c.content='<html><head><title>SECRETHEAD</title></head><body><h1>%s</h1>%s</body></html>'%(t,body); b.add_item(c); ch.append(c)
b.toc=ch; b.add_item(epub.EpubNcx()); b.add_item(epub.EpubNav()); b.spine=ch; epub.write_epub(D+'book.epub',b)
# ---- rtf, as Word and WordPad write it
rtf=r'''{\rtf1\ansi\ansicpg1252\deff0{\fonttbl{\f0\fswiss\fcharset0 Calibri;}{\f1\fnil\fcharset204 Arial CYR;}{\f2\froman\fcharset238{\*\falt Times}Times CE;}}{\colortbl;\red0\green0\blue0;}{\stylesheet{\s0 Normal;}{\s1 heading 1;}}{\info{\author SECRETAUTHOR}}
{\header \pard Kept for you\par}\pard\outlinelevel0\b Letter\b0\par
\pard Dear Zo\'eb, the caf\'e9 costs \'8012 \u8212 ? \ldblquote ok\rdblquote . \u-10179 ?\u-8704 ?\par
{\f1 \'cf\'f0\'e8\'e2\'e5\'f2}{\f2  \'f8\'ed}\par
{\listtext\pard\plain 1.\tab}First\par{\listtext\pard\plain 2.\tab}Second{\footnote\pard\plain A small note}\par
{\v SECRETHIDDEN}{\deleted SECRETDELETED}Seen\par
\trowd\cellx100\cellx200\pard\intbl Part\cell Price\cell\row\trowd\cellx100\cellx200\pard\intbl Pump\par two\cell 120\cell\row
\pard{\field{\*\fldinst HYPERLINK "http://x/SECRETLINK"}{\fldrslt our site}} end{\*\unknown SECRETUNKNOWN}{\pict\wmetafile8 \bin5 }}}{x}.\par
}'''.encode('latin-1'); open(D+'letter.rtf','wb').write(rtf)
# ---- locked, old
from msoffcrypto.format import ooxml
x=ooxml.OOXMLFile(open(D+'report.docx','rb')); x.encrypt('secret',open(D+'locked.docx','wb'))
# ---- PDF
from reportlab.pdfgen import canvas
from reportlab.lib.utils import ImageReader
from reportlab.pdfbase import pdfmetrics
from PIL import Image, ImageDraw
def scan(t):
    i=Image.new('L',(620,877),245); g=ImageDraw.Draw(i); g.text((80,100),t,fill=20,font_size=40); 
    b=io.BytesIO(); i.save(b,'JPEG',quality=60); b.seek(0); return ImageReader(b)
c=canvas.Canvas(D+'guide.pdf',invariant=1); W,H=c._pagesize
c.setFont('Helvetica-Bold',20); c.drawString(72,H-80,'Heat pump guide'); c.setFont('Helvetica',11)
for i,l in enumerate(['Keep the flow at 35 degrees in spring and autumn.','The filter costs £12.50 and lasts a year — no longer.','Café, naïve and coöperate are spelled so.']): c.drawString(72,H-120-16*i,l)
c.showPage()
for col,x in enumerate([72,320]):
    t=c.beginText(x,H-80); t.setFont('Helvetica',11)
    for n in range(1,13): t.textLine('%s column, line %d of twelve.'%(['Left','Right'][col],n))
    c.drawText(t)
c.showPage(); c.drawImage(scan('A photographed page'),0,0,W,H); c.showPage()
c.setFont('Helvetica',11); c.drawString(72,H-80,'The last page has words again, more than twenty letters.'); c.drawImage(scan('chart'),72,200,200,200); c.showPage(); c.save()
c=canvas.Canvas(D+'scan.pdf',invariant=1)
for n in range(3): c.drawImage(scan('Scanned page %d'%(n+1)),0,0,W,H); c.showPage()
c.save()
c=canvas.Canvas(D+'long.pdf',invariant=1)
for n in range(1,121):
    t=c.beginText(40,H-40); t.setFont('Helvetica',8); t.textLine('This is page number %d of a long manual.'%n)
    for l in range(70): t.textLine('Every line of this manual says much the same as the one above it, so that the file stays small.')
    c.drawText(t); c.showPage()
c.save()
