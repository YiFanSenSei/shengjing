'use strict';
// Run the page's scoring functions, leaving the DOM and all I/O uninitialized.
const fs = require('node:fs');
const assert = require('node:assert/strict');
const path = require('node:path');
const vm = require('node:vm');
const html=fs.readFileSync(path.join(__dirname,'../evaluation/plan-trial.html'),'utf8');
assert.match(html,/default-src 'none'/);
assert.doesNotMatch(html,/\b(fetch|sessionStorage|localStorage|indexedDB|WebSocket|sendBeacon)\b/);
const src = html.split('<script>')[1].split('</script>')[0];
const model = vm.runInNewContext(src.slice(0,src.indexOf("window.addEventListener('pagehide'"))+
  ';({schedule,summary,compare,remaining,exportRows(list){people=list;return aggregate()}})',{});
for(const online of [true,false]){
  const names=online?['button','local','model']:['button','local'];
  const permutations=[new Map(), new Map(), new Map()];
  for(let n=0;n<6;n++){
    const order=model.schedule(online,n);
    assert.equal(order.length,3*names.length);
    for(const task of [0,1,2]){
      const routes=order.filter(r=>r.task===task).map(r=>r.route);
      assert.equal([...routes].sort().join(),names.join());
      const signature=routes.join();
      permutations[task].set(signature,1+(permutations[task].get(signature)??0));
    }
  }
  for(const perm of permutations){
    assert.equal(perm.size,online?6:2);
    for(const n of perm.values())assert.equal(n,online?1:3);
  }
}
function row(task,route,ms,outcome='correct',help='no'){
  return {task,route,ms,outcome,help,taps:null,first:'yes',retry:'no'};
}
function person(slot,results){
  return {slot,results,cloud:false,early:false,group:'hearing'};
}
const people=[
  person(11,[row(0,'button',800),row(0,'local',500),
             row(1,'button',200),row(1,'local',400),
             row(2,'button',180000,'timeout'),row(2,'local',500)]),
  person(13,[row(0,'button',550),row(0,'local',700),
             row(1,'button',800),row(1,'local',400,'correct','yes'),
             row(2,'button',1000,'fault'),row(2,'local',900,'wrong')])
];
const data=model.exportRows(people);
assert.equal(data.blocks.length,1);
const {stats,comparisons:[diff]}=data.blocks[0];
assert.equal(stats.button.timeout,1);
assert.equal(stats.button.fault,1);
assert.equal(stats.local.wrong,1);
assert.equal(stats.local.help,1);
assert.equal(stats.local.independent,4);
assert.equal(stats.local.tapsMedian,null);
assert.equal(stats.local.timeMedianMs,500);
assert.equal(diff.both,3);
assert.equal(diff.gained,1);
assert.equal(diff.lost,1);
assert.equal(diff.neither,1);
assert.equal(diff.pairs,6);
// Median per person (-50 ms, +150 ms), not the pooled median (+150 ms).
assert.equal(diff.medianOfPersonTimeDifferencesMs,50);
assert.doesNotMatch(JSON.stringify(data),/"(slot|results|cue|task|active|ms|text)"/);
const rest=model.remaining(model.schedule(true,0).slice(2),true);
assert.equal(model.summary(rest).declined,3);
assert.equal(model.summary(rest).unstarted,4);
assert.equal(model.summary(rest).attempts,0);
assert.equal(model.summary(rest).timeMedianMs,null);
assert.equal(model.compare([person(1,rest)],'local','model').pairs,0);
assert.equal(model.exportRows([]).blocks.length,0);
console.log('Trial scoring, refusal, route balance and anonymous output passed.');
