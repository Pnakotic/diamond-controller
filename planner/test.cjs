// Run with Node and Playwright installed. No network or vehicle required.
const {chromium}=require('playwright');
const assert=require('node:assert/strict');
const fs=require('node:fs');
const path=require('node:path');
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.CHROMIUM || undefined});
 try {
  const page=await browser.newPage({viewport:{width:375,height:812}});
  const errors=[];
  page.on('pageerror',err=>errors.push(err.message));
  page.setDefaultTimeout(2500);
  const el=s=>page.locator(s);
  const press=name=>page.getByRole('button',{name,exact:true}).click();
  const state=async folded=>assert.equal(await el('#position').innerText(),folded?'Mirrors folded':'Mirrors open');
  const mode=i=>el('#mode').selectOption({index:i});
  const fit=async()=>assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
  const html=fs.readFileSync(path.join(__dirname,'index.html'),'utf8');
  await page.route('**/*',route=>route.fulfill({contentType:'text/html',body:html}));
  await page.goto('https://demo.invalid/');
  assert.deepEqual(errors,[]);
  await fit();
  if(process.env.SCREENSHOT)await page.screenshot({path:process.env.SCREENSHOT});
  // Drive the same local diagnostic UI used in the bundled demo.
  assert.equal(await el('#scenario option').count(),9);
  await press('Run simulation');await press('Cancel simulation');
  assert.equal(await el('#phase').innerText(),'Cancelled');
  await press('Run simulation');
  await el('#scenario').selectOption('DROP');
  assert.equal(await el('#trace>div').count(),0);
  for (const [id,label,rows] of [
   ['LOW','Low voltage reading',4],['HIGH','High voltage reading',4],
   ['PARTIAL','Limited replies',4],['UNKNOWN','Unrecognised identity',4],
   ['BAD_VOLTAGE','Limited replies',4],['TIMEOUT','Timed out',3],
   ['DROP','Connection lost',3],['BAD_BYTES','Invalid serial reply',2],
   ['NORMAL','Adapter replied',4]
  ]){
   await el('#scenario').selectOption(id);
   await el('#run').click();
   await el('#conclusion').waitFor({state:'visible',timeout:4500});
   assert.equal(await el('#diagnosis').innerText(),label);
   assert.equal(await el('#trace>div').count(),rows);
   if(rows<4)assert.doesNotMatch(await el('#trace').innerText(),/ATRV/);
   await fit();
   if(process.env.SCREENSHOT&&id==='TIMEOUT')await page.screenshot({path:process.env.SCREENSHOT+'.error.png',fullPage:true});
   await press('Show text report');
   assert.match(await el('#log').inputValue(),/SIMULATION ONLY/);
   await press('Hide text report');
  }
  await press('Supply & CAN');
  assert.match(await el('#findings').innerText(),/Check supply voltage first/);
  await el('#codes').fill('b16a2,b16A2; P9999');
  await press('Explain');
  assert.equal(await el('#findings b').count(),2);
  assert.match(await el('#findings').innerText(),/Blown turn-signal/);
  assert.match(await el('#findings').innerText(),/Outside/);
  await press('Rain sensor');
  assert.match(await el('#findings').innerText(),/U0231/);
  await press('Mirror lab');
  assert.equal(await el('.row').count(),28);
  await press('Lock');await state(false);
  await press('Cabin switch');await state(true);
  await press('Unlock');await state(true);
  await press('Summer');await press('Lock');await state(true);
  await press('Unlock');await state(false);
  await mode(1);await press('Cabin switch');await state(true);
  await press('Simulate 30 km/h');await state(false);
  await mode(2);await el('#extra').click();await state(false);
  await el('#extra').click();await state(true);
  await page.reload();await press('Mirror lab');
  assert.equal(await el('#mode').evaluate(s=>s.selectedIndex),2);
  await press('Winter');assert.equal(await el('#mode').evaluate(s=>s.selectedIndex),0);
  await page.getByLabel('Auto fold mirror',{exact:true}).selectOption('Open Vehicle SPD');
  assert.equal(await el('#mode').evaluate(s=>s.selectedIndex),1);
  await page.reload();await press('Mirror lab');
  assert.equal(await el('#mode').evaluate(s=>s.selectedIndex),1);
  await mode(0);
  await press('Compare');await fit();assert.equal(await el('.compare').count(),6);
  await press('Data · 105');await fit();assert.equal(await el('.item').count(),105);
  await el('#search').fill('mirror');assert.equal(await el('.item').count(),3);
  await press('Faults · 56');assert.equal(await el('.item').count(),56);
  await el('#search').fill('B210A');assert.equal(await el('.item').count(),1);
  await press('My plan · 5');await press('Show plan to copy');
  assert.match(await el('#copyArea').inputValue(),/Not Auto/);
  await page.goto('https://standalone.invalid/');
  await page.setViewportSize({width:320,height:680});await fit();
  await press('Mirror lab');await press('My plan · 5');
  const [file]=await Promise.all([page.waitForEvent('download'),press('Save plan as text')]);
  assert.match(fs.readFileSync(await file.path(),'utf8'),/Winter/);
  await page.setViewportSize({width:1280,height:840});await fit();
  assert.deepEqual(errors,[]);
  console.log('Diagnostics, mirror modes, profiles, comparison, reference lists, layout and export passed.');
 } finally {await browser.close()}
})().catch(err=>{console.error(err);process.exitCode=1});
