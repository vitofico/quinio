import { writeFileSync } from 'node:fs'
import { it } from 'vitest'
import { bookSearch } from './bookSearch'
import { chapterSearchText } from './publication'
import { type Epub } from '../books/epub'

it.skipIf(process.env.QUINIO_READER_BENCHMARK !== '1')('measures related searches across 200 chapters',()=>{
 const epub={spine:Array.from({length:200},(_,i)=>({href:''+i})),text:(href:string)=>`<html xmlns="http://www.w3.org/1999/xhtml"><body><p>${('Reading café 字 chapter '+href+' ').repeat(100)}</p></body></html>`} as unknown as Epub
 let start=performance.now()
 for(let query=0;query<5;query++)for(let chapter=0;chapter<200;chapter++)chapterSearchText(epub,''+chapter).includes('chapter '+query)
 const uncachedMs=performance.now()-start,search=bookSearch(epub)
 start=performance.now()
 for(let query=0;query<5;query++)for(let chapter=0;chapter<200;chapter++)search.chapter(chapter,'chapter '+query,1000)
 const metrics={chapters:200,queries:5,uncachedMs,cachedMs:performance.now()-start}
 writeFileSync(process.env.QUINIO_BENCHMARK_OUTPUT ?? '/private/tmp/quinio-search-measurement.json',JSON.stringify(metrics,null,2))
 console.log('Quinio search measurement',JSON.stringify(metrics))
 search.clear()
},30_000)
