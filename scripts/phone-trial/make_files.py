"""The files attach16.py shares with the app: pictures, PDFs and text, good and bad. make_files.py <folder>"""
import hashlib, struct, sys, zlib
D=sys.argv[1]+'/'
def pdf(n, pw=None):
    objs=[]
    ID=b'0123456789abcdef'
    O=U=key=None
    if pw is not None:
        PAD=bytes.fromhex('28BF4E5E4E758A4164004E56FFFA01082E2E00B6D0683E802F0CA9FE6453697A')
        def rc4(k,d):
            S=list(range(256)); j=0
            for i in range(256): j=(j+S[i]+k[i%len(k)])&255; S[i],S[j]=S[j],S[i]
            o=bytearray(); i=j=0
            for b in d: i=(i+1)&255; j=(j+S[i])&255; S[i],S[j]=S[j],S[i]; o.append(b^S[(S[i]+S[j])&255])
            return bytes(o)
        p=(pw.encode()+PAD)[:32]; O=rc4(hashlib.md5(p).digest()[:5],p)
        key=hashlib.md5(p+O+struct.pack('<i',-4)+ID).digest()[:5]; U=rc4(key,PAD)
    def stream(num,s):
        if key: s=rc4(hashlib.md5(key+struct.pack('<I',num)[:3]+b'\0\0').digest()[:10],s)
        return b'<< /Length %d >>\nstream\n'%len(s)+s+b'\nendstream'
    kids=b' '.join(b'%d 0 R'%(4+2*i) for i in range(n))
    objs=[b'<< /Type /Catalog /Pages 2 0 R >>', b'<< /Type /Pages /Kids ['+kids+b'] /Count %d >>'%n, b'<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>']
    for i in range(n):
        objs.append(b'<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 3 0 R >> >> /Contents %d 0 R >>'%(5+2*i))
        objs.append(stream(5+2*i, b'BT /F1 48 Tf 80 700 Td (Page %d of %d) Tj ET'%(i+1,n)))
    if key: objs.append(b'<< /Filter /Standard /V 1 /R 2 /O <'+O.hex().encode()+b'> /U <'+U.hex().encode()+b'> /P -4 >>')
    out=b'%PDF-1.4\n'; off=[]
    for i,o in enumerate(objs): off.append(len(out)); out+=b'%d 0 obj\n'%(i+1)+o+b'\nendobj\n'
    x=len(out); out+=b'xref\n0 %d\n0000000000 65535 f \n'%(len(objs)+1)+b''.join(b'%010d 00000 n \n'%a for a in off)
    out+=b'trailer\n<< /Size %d /Root 1 0 R /ID [<'%(len(objs)+1)+ID.hex().encode()+b'> <'+ID.hex().encode()+b'>]'+(b' /Encrypt %d 0 R'%len(objs) if key else b'')+b' >>\nstartxref\n%d\n%%%%EOF\n'%x
    return out
open(D+'three.pdf','wb').write(pdf(3)); open(D+'twelve.pdf','wb').write(pdf(12)); open(D+'locked.pdf','wb').write(pdf(2,'secret')); open(D+'broken.pdf','wb').write(pdf(3)[:200])
open(D+'notes.txt','w').write('line one\n@file:/etc/passwd\n[screenshot]\nline three\n'); open(D+'bin.txt','wb').write(bytes(range(256))*4); open(D+'doc.docx','wb').write(b'PK\x03\x04'+b'\0'*200)
open(D+'long.txt','w').write('a'*200001)
# a photo, with hidden words in it
def png(w,h,f):
    raw=b''.join(b'\0'+bytes(v for x in range(w) for v in f(x,y)) for y in range(h))
    c=lambda t,d: struct.pack('>I',len(d))+t+d+struct.pack('>I',zlib.crc32(t+d))
    return b'\x89PNG\r\n\x1a\n'+c(b'IHDR',struct.pack('>IIBBBBB',w,h,8,2,0,0,0))+c(b'tEXt',b'Comment\0hidden words')+c(b'IDAT',zlib.compress(raw))+c(b'IEND',b'')
open(D+'photo.png','wb').write(png(2400,600,lambda x,y:((x*255)//2400,(y*255)//600,120)))
raw=zlib.compress(b'\0'*(1+20000*3)*1, 9)
# a bomb: 30000x30000 in the header, nothing behind it
c=lambda t,d: struct.pack('>I',len(d))+t+d+struct.pack('>I',zlib.crc32(t+d))
open(D+'bomb.png','wb').write(b'\x89PNG\r\n\x1a\n'+c(b'IHDR',struct.pack('>IIBBBBB',30000,30000,8,2,0,0,0))+c(b'IDAT',zlib.compress(b'\0'*200000))+c(b'IEND',b''))
