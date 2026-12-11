import { Blob as NodeBlob } from 'node:buffer'
import { zipSync, strToU8 } from 'fflate'
import { expect, it } from 'vitest'
import { bookSearch } from './bookSearch'
import { chapterSearchText } from './publication'
import { openEpub, type Epub } from '../books/epub'

it.skipIf(process.env.QUINIO_READER_BENCHMARK !== '1')('measures related searches across 200 chapters',()=>{
 const epub={spine:Array.from({length:200},(_,i)=>({href:''+i})),text:(href:string)=>`<html xmlns="http://www.w3.org/1999/xhtml"><body><p>${('Reading café 字 chapter '+href+' ').repeat(100)}</p></body></html>`} as unknown as Epub
 let start=performance.now()
 for(let query=0;query<5;query++)for(let chapter=0;chapter<200;chapter++)chapterSearchText(epub,''+chapter).includes('chapter '+query)
 const uncachedMs=performance.now()-start,search=bookSearch(epub)
 start=performance.now()
 for(let query=0;query<5;query++)for(let chapter=0;chapter<200;chapter++)search.chapter(chapter,'chapter '+query,1000)
 console.log('Quinio search measurement',JSON.stringify({chapters:200,queries:5,uncachedMs,cachedMs:performance.now()-start}))
 search.clear()
},30_000)
it.skipIf(process.env.QUINIO_READER_BENCHMARK !== '1')('samples process RSS and heap while expanding a 32 MiB illustrated archive',async()=>{
 const entries:Record<string,Uint8Array>={
  'META-INF/container.xml':strToU8('<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>'),
  'book.opf':strToU8('<package xmlns="http://www.idpf.org/2007/opf"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Memory trial</dc:title></metadata><manifest><item id="one" href="one.xhtml" media-type="application/xhtml+xml"/><item id="image" href="image.png" media-type="image/png"/></manifest><spine><itemref idref="one"/></spine></package>'),
  'one.xhtml':strToU8('<html xmlns="http://www.w3.org/1999/xhtml"><body><img src="image.png"/></body></html>'),
  'image.png':new Uint8Array(32*1024*1024),
 }
 let state=0x1234abcd
 for(let i=0;i<entries['image.png'].length;i++){state^=state<<13;state^=state>>>17;state^=state<<5;entries['image.png'][i]=state&255}
 const compressed=zipSync(entries),blob=new NodeBlob([Uint8Array.from(compressed)]) as unknown as Blob
 const initial=process.memoryUsage(),start=performance.now()
 let peakRss=initial.rss,peakHeap=initial.heapUsed
 const timer=setInterval(()=>{const usage=process.memoryUsage();peakRss=Math.max(peakRss,usage.rss);peakHeap=Math.max(peakHeap,usage.heapUsed)},2)
 try{
  const epub=await openEpub(blob)
  const final=process.memoryUsage();peakRss=Math.max(peakRss,final.rss);peakHeap=Math.max(peakHeap,final.heapUsed)
  expect(epub.bytes('image.png')?.length).toBe(32*1024*1024)
  console.log('Quinio expansion measurement',JSON.stringify({environment:'Node process with jsdom; excludes browser image decoding',archiveMiB:compressed.length/1048576,openMs:performance.now()-start,peakRssDeltaMiB:(peakRss-initial.rss)/1048576,peakHeapDeltaMiB:(peakHeap-initial.heapUsed)/1048576}))
 }finally{clearInterval(timer)}
},60_000)
