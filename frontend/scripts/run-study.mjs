import assert from 'node:assert/strict'
import { readFile, writeFile } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'
import { createServer } from 'vite'
import vue from '@vitejs/plugin-vue'
import { chromium } from 'playwright'

const phase=process.argv[2],output=process.env.WORD_GAME_OUTPUT,backend=process.env.WORD_GAME_BACKEND,port=Number(process.env.WORD_GAME_FRONTEND_PORT)
assert.ok(output&&port&&/^http:\/\/127\.0\.0\.1:\d+$/.test(backend))
const server=await createServer({configFile:false,root:fileURLToPath(new URL('../',import.meta.url)),plugins:[vue()],logLevel:'error',optimizeDeps:{include:['libsodium-wrappers-sumo']},server:{host:'127.0.0.1',port,strictPort:true,proxy:{'/api':backend}}})
let browser,page
try{
  await server.listen();browser=await chromium.launch({channel:'chrome'})
  const context=await browser.newContext({viewport:{width:1440,height:1000},...(phase!=='play'?{storageState:output+'/browser.json'}:{})})
  page=await context.newPage()
  const errors=[];page.on('pageerror',error=>errors.push(error.message))
  await page.goto(`http://127.0.0.1:${port}`)
  const call=(path,method='GET',body,operation=crypto.randomUUID())=>page.evaluate(async({path,method,body,operation})=>{
    const{api}=await import('/src/shared/api/client.ts')
    try{return{status:200,value:await api(path,{method,body:body===undefined?undefined:JSON.stringify(body),headers:{'Idempotency-Key':operation}})}}
    catch(error){return{status:error.status,code:error.code}}
  },{path,method,body,operation})
  const study='/home/english/study',games='/home/english/word-games'
  const openStudy=async()=>{await page.locator('.global-sidebar').getByRole('button',{name:'学习',exact:true}).click();await page.getByRole('button',{name:'词库与计划',exact:true}).click();await learning().locator('.study-summary').waitFor()}
  const learning=()=>page.getByRole('region',{name:'英语学习',exact:true})
  const closeStudy=()=>learning().getByRole('button',{name:'返回每日文章',exact:true}).click()
  const chooseRadio=(root,name)=>root.locator('.ant-radio-button-wrapper').filter({hasText:new RegExp('^'+name+'$')}).click()
  const studyTab=name=>chooseRadio(learning(),name)
  const push=async(payload,token)=>{
    const response=await context.request.post(`http://127.0.0.1:${port}/api/v1/hooks/english`,{headers:{Authorization:'Bearer '+token},data:payload})
    return{status:response.status(),value:await response.json()}
  }
  if(phase==='restart'){
    const saved=JSON.parse(await readFile(output+'/result.json','utf8'))
    const dashboard=(await call(study)).value
    assert.equal(dashboard.plan.id,saved.plan.id)
    assert.deepEqual(dashboard.plan.tasks,saved.plan.tasks)
    assert.equal((await call(games+'/'+saved.gameId)).value.completed,true)
    assert.deepEqual((await call(games+'/'+saved.spellingId)).value.skipped,[saved.skippedWord])
    assert.equal((await push(saved.legacy,saved.token)).value.duplicate,true)
    assert.equal((await push(saved.payload,saved.token)).value.duplicate,true)
    const persisted=(await call('/home/english?date='+saved.plan.date+'&batch='+saved.batchId)).value.latest.content
    assert.equal(persisted.words[0].exampleTranslation,'今天我们使用 apple。')
    await openStudy();await studyTab('短句练习')
    await learning().getByText('自评已保存：需要改进。后续复习已安排。',{exact:true}).waitFor()
    console.log('PASS study restart: exact persisted plan/tasks, self-assessments, word game and old-format receipt survived a real backend restart')
  }else if(phase==='review'){
    const before=(await call(study)).value;assert.equal(before.plan,null)
    const created=await call(study+'/plans','POST');assert.equal(created.status,200)
    assert.ok(created.value.tasks.every(task=>task.kind==='sentence'))
    assert.ok(created.value.tasks.some(task=>task.mode==='en-zh'))
    assert.equal((await call(games,'POST',{mode:'matching'})).value.words.length,6)
    console.log('PASS study review: only due sentence tasks enter the new date plan; random vocabulary rounds remain available')
  }else{
    assert.equal((await call('/auth/initialize','POST',{username:'study-it',password:process.env.WORD_GAME_PASSWORD,setupToken:process.env.WORD_GAME_SETUP_TOKEN})).status,200)
    const state=(await call('/home/english/webhook')).value
    const credential=(await call('/home/english/webhook','POST',{baseRevision:state.revision,action:'rotate'})).value
    const words=['apple','bright','create','dream','effort','future'].map((word,index)=>({word,phonetic:null,meaning:'测试释义'+index,example:'We use '+word+' today.'}))
    const legacy={requestId:'study-old',date:'2000-01-01',articles:[{title:'Legacy article',text:'Keep learning.',translation:'坚持学习。'}],words}
    assert.equal((await push(legacy,credential.token)).status,200)
    const sentences=[{text:'Learning takes time.',translation:'学习需要时间。'},{text:'Small steps help.',translation:'小小的进步也有帮助。'}]
    const payload={requestId:'study-paired',articles:[{title:'Paired article',text:'Learning takes time. Small steps help.',translation:'学习需要时间。小小的进步也有帮助。',sentences}],words:[...words.map((word,index)=>index===0?{...word,exampleTranslation:'今天我们使用 apple。'}:word),{word:'apple',phonetic:null,meaning:'另一种释义',example:'Another apple.',exampleTranslation:'另一个苹果。'}]}
    const received=await push(payload,credential.token);assert.equal(received.status,200)
    assert.equal((await push(legacy,credential.token)).value.duplicate,true)
    assert.equal((await push({...payload,requestId:'bad-pair',articles:[{...payload.articles[0],text:'Unrelated full text.'}]},credential.token)).value.code,'SENTENCE_TEXT_MISMATCH')
    assert.equal((await push({...payload,requestId:'long-example-translation',words:[{...words[0],exampleTranslation:'译'.repeat(4001)}]},credential.token)).status,400)
    assert.equal((await push({...payload,requestId:'orphan-example-translation',words:[{...words[0],example:null,exampleTranslation:'无英文例句'}]},credential.token)).status,400)
    await page.reload();await page.locator('.global-sidebar').getByRole('button',{name:'学习',exact:true}).click();await chooseRadio(page,'推送文章');await page.getByText('Paired article',{exact:true}).waitFor()
    await chooseRadio(page,'逐句对照')
    assert.equal(await page.getByLabel('逐句英中对照').locator('li').count(),2)
    assert.equal(await page.getByRole('button',{name:'朗读第 1 句',exact:true}).count(),1)
    await page.screenshot({path:output+'/bilingual.png'})
    await chooseRadio(page,'全文对照')
    const full=page.getByLabel('全文英中对照')
    assert.equal(await full.getByLabel('全文原文').locator('p').innerText(),payload.articles[0].text)
    assert.equal(await full.getByLabel('全文译文').locator('p').innerText(),payload.articles[0].translation)
    assert.equal(await full.evaluate(el=>getComputedStyle(el).gridTemplateColumns.split(' ').length),2)
    await page.screenshot({path:output+'/full-bilingual-desktop.png'})
    await page.setViewportSize({width:375,height:844})
    assert.equal(await full.evaluate(el=>getComputedStyle(el).gridTemplateColumns.split(' ').length),1)
    assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth))
    await page.screenshot({path:output+'/full-bilingual-mobile.png'})
    await page.setViewportSize({width:1440,height:1000})
    await chooseRadio(page,'单词')
    const firstExample=page.locator('.english-words .word-example').first()
    assert.equal(await firstExample.locator('.word-example-translation').count(),0)
    await firstExample.getByRole('button',{name:'查看例句译文',exact:true}).click()
    assert.equal(await firstExample.locator('.word-example-translation').innerText(),payload.words[0].exampleTranslation)
    await firstExample.getByRole('button',{name:'收起例句译文',exact:true}).focus()
    await page.keyboard.press('Enter')
    assert.equal(await firstExample.locator('.word-example-translation').count(),0)
    assert.ok(await page.locator('.word-example-missing').count()>0)
    await firstExample.getByRole('button',{name:'查看例句译文',exact:true}).click()
    await page.screenshot({path:output+'/word-example-translation.png'})
    await chooseRadio(page,'文章 / 句子')
    const dashboard=(await call(study)).value
    assert.equal(dashboard.words,7);assert.equal(dashboard.sentences,2)
    assert.equal(dashboard.settings.newLimit,10);assert.equal(dashboard.settings.reviewLimit,20);assert.equal(dashboard.settings.sentenceLimit,3)
    assert.equal((await call(study+'/settings','PUT',{baseRevision:dashboard.settings.revision,newLimit:2,reviewLimit:2,sentenceLimit:1})).status,200)
    const emptyVocabulary=(await call(study+'/items')).value
    assert.ok(emptyVocabulary.items.some(item=>item.sources.length===2))
    assert.equal(emptyVocabulary.total,7)
    assert.equal(emptyVocabulary.items.find(item=>item.meaning==='另一种释义').word.exampleTranslation,'另一个苹果。')
    await openStudy()
    assert.equal((await call(study)).value.plan,null)
    const roundResponse=()=>page.waitForResponse(response=>response.url().endsWith('/word-games')&&response.request().method()==='POST'&&response.ok())
    const create=roundResponse()
    await learning().getByRole('button',{name:'开始挑战',exact:true}).click()
    const game=await(await create).json()
    const challenge=page.getByRole('dialog',{name:'单词挑战',exact:true})
    assert.equal(game.batchId,null)
    assert.equal(game.sourceCount,7)
    assert.equal(game.words.length,6)
    const answer=async(wordId,meaningId)=>{
      await challenge.locator(`[data-word-choice="${wordId}"]`).click();await challenge.locator(`[data-meaning-choice="${meaningId}"]`).click()
      await challenge.getByText('本轮答题已同步',{exact:true}).waitFor()
    }
    await answer(0,1)
    for(const {id} of game.words)await answer(id,id)
    assert.equal((await call(games+'/'+game.id)).value.completed,true)
    const repeat=roundResponse()
    await challenge.getByRole('button',{name:'再来一轮',exact:true}).click()
    const repeated=await(await repeat).json()
    assert.notEqual(repeated.id,game.id)
    assert.equal(repeated.batchId,null)
    assert.equal(repeated.sourceCount,7)
    assert.equal(repeated.words.length,6)
    await challenge.locator('.word-game-footer button').click()
    await chooseRadio(learning(),'拼写')
    const spellCreate=roundResponse()
    await learning().getByRole('button',{name:'开始挑战',exact:true}).click()
    let spelling=await(await spellCreate).json()
    const skippedWord=spelling.spellingPrompt.wordId
    const expected=spelling.words.find(word=>word.id===skippedWord).label
    const skipBody={baseRevision:spelling.revision,wordId:skippedWord,skip:true}
    assert.equal((await call(games+'/'+spelling.id+'/answers','POST',skipBody)).code,'WORD_SKIP_NOT_READY')
    const spellingInput=challenge.getByRole('textbox',{name:'英文拼写',exact:true})
    for(const hint of ['首字母','尾字母','字数']){
      await challenge.getByRole('button',{name:hint+'提示',exact:true}).click()
      await challenge.locator('.word-spelling-hint').filter({hasText:new RegExp('^'+hint+'：')}).waitFor()
    }
    assert.equal(await challenge.getByRole('button',{name:'听当前单词发音',exact:true}).count(),1)
    const nextAnswer=()=>page.waitForResponse(response=>response.url().endsWith('/word-games/'+spelling.id+'/answers')&&response.ok())
    const reveal=challenge.getByRole('button',{name:'查看单词',exact:true})
    for(let count=1;count<=3;count++){
      assert.equal(await reveal.count(),0)
      const attempt=nextAnswer()
      await spellingInput.fill('incorrect-fixture')
      await spellingInput.press('Enter')
      spelling=await(await attempt).json()
      assert.equal(spelling.spellingPrompt.wrongAttempts,count)
    }
    await reveal.waitFor()
    await challenge.locator('.word-game-footer button').click()
    await learning().getByRole('button',{name:'继续挑战',exact:true}).click()
    assert.equal(await challenge.getByRole('button',{name:'跳过这题',exact:true}).count(),0)
    await reveal.click()
    assert.equal(await challenge.locator('.word-spelling-readback strong').innerText(),expected)
    await page.setViewportSize({width:375,height:844})
    await page.screenshot({path:output+'/spelling-reveal-mobile.png',animations:'disabled'})
    assert.ok(await challenge.evaluate(dialog=>dialog.scrollWidth<=dialog.clientWidth+1))
    await page.setViewportSize({width:1440,height:1000})
    const skip=nextAnswer()
    await challenge.getByRole('button',{name:'跳过这题',exact:true}).click()
    const skipResponse=await skip
    spelling=await skipResponse.json()
    assert.equal(spelling.attempts,3)
    assert.deepEqual(spelling.matched,[])
    assert.deepEqual(spelling.skipped,[skippedWord])
    assert.equal(spelling.spellingPrompt.wrongAttempts,0)
    assert.notEqual(spelling.spellingPrompt.wordId,skippedWord)
    const retry=await call(games+'/'+spelling.id+'/answers','POST',skipResponse.request().postDataJSON(),skipResponse.request().headers()['idempotency-key'])
    assert.equal(retry.value.revision,spelling.revision)
    assert.deepEqual(retry.value.skipped,[skippedWord])
    assert.equal(await reveal.count(),0)
    await challenge.getByText('本轮答题已同步',{exact:true}).waitFor()
    await challenge.locator('.word-game-footer button').click()
    await studyTab('累计错词');await learning().locator('.study-word-list li').first().waitFor()
    assert.ok((await call(study+'/items?wrong=true&query='+encodeURIComponent(expected))).value.items.some(item=>item.progress.some(entry=>entry.mode==='spelling'&&entry.mistakes===3)))
    await studyTab('短句练习')
    await learning().getByRole('button',{name:'生成今日短句计划',exact:true}).click()
    const translation=learning().getByRole('textbox',{name:'我的译文',exact:true})
    await translation.waitFor()
    let plan=(await call(study)).value.plan
    assert.equal(plan.tasks.length,2)
    assert.ok(plan.tasks.every(task=>task.kind==='sentence'))
    assert.equal(plan.tasks[0].reference,null)
    assert.equal((await call(study+'/plans','POST')).value.id,plan.id)
    await translation.fill('我的测试译文')
    await learning().getByRole('button',{name:'保存译文草稿',exact:true}).click()
    await learning().getByText('服务器译文已保存',{exact:true}).waitFor()
    await closeStudy();await openStudy();await studyTab('短句练习')
    assert.equal(await translation.inputValue(),'我的测试译文')
    await learning().getByRole('button',{name:'提交并查看参考译文',exact:true}).click()
    await learning().getByRole('heading',{name:'参考译文',exact:true}).waitFor()
    await learning().getByRole('button',{name:'需要改进',exact:true}).click()
    await learning().getByText('自评已保存：需要改进。后续复习已安排。',{exact:true}).waitFor()
    await chooseRadio(learning(),'中译英')
    assert.equal(await learning().getByRole('button',{name:'朗读参考英文',exact:true}).count(),0)
    await translation.fill('A different expression for my practice.')
    await learning().getByRole('button',{name:'提交并查看参考译文',exact:true}).click()
    await learning().getByRole('button',{name:'朗读参考英文',exact:true}).waitFor()
    const taskPattern='**/study/tasks/*'
    let lose=true
    await page.route(taskPattern,async route=>{
      if(lose&&route.request().postDataJSON()?.action==='rate'){lose=false;await route.fetch();await route.abort('failed')}
      else await route.continue()
    })
    await learning().getByRole('button',{name:'基本表达正确',exact:true}).click()
    await learning().getByRole('button',{name:'重试保存',exact:true}).waitFor()
    await closeStudy();await openStudy();await studyTab('短句练习')
    await chooseRadio(learning(),'中译英')
    await learning().getByText('自评已保存：基本表达正确。后续复习已安排。',{exact:true}).waitFor()
    await page.unroute(taskPattern)
    plan=(await call(study)).value.plan
    assert.equal(plan.tasks.filter(task=>task.completed).length,2)
    assert.equal((await call(study+'/items?kind=sentence&wrong=true')).value.total,1)
    await page.setViewportSize({width:375,height:844})
    assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth))
    await page.screenshot({path:output+'/translation-mobile.png',animations:'disabled'})
    await page.setViewportSize({width:1440,height:1000})
    await page.screenshot({path:output+'/translation-desktop.png',animations:'disabled'})
    const anon=await browser.newContext()
    assert.equal((await anon.request.get(`http://127.0.0.1:${port}/api/v1${study}`)).status(),401)
    assert.equal((await anon.request.get(`http://127.0.0.1:${port}/api/v1${study}`,{headers:{Authorization:'Bearer '+credential.token}})).status(),401)
    await anon.close()
    await context.storageState({path:output+'/browser.json'})
    await writeFile(output+'/result.json',JSON.stringify({plan,gameId:game.id,spellingId:spelling.id,skippedWord,legacy,payload,batchId:received.value.id,token:credential.token}))
    console.log('PASS real study: repeatable catalog rounds, spelling hints and persisted skip, sentence-only daily plan, bilingual material, persistent drafts and self-assessment')
  }
  assert.deepEqual(errors,[])
}catch(error){await page?.screenshot({path:output+'/failure-'+phase+'.png',fullPage:true}).catch(()=>{});throw error}
finally{await browser?.close();await server.close()}
