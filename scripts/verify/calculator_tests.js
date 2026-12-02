'use strict';
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const root = path.join(__dirname, '../../app/src/main/assets/keyboard');
const source=fs.readFileSync(path.join(root,'keyboard.js'),'utf8');
const runtime=source.slice(0,source.indexOf('/* END CALCULATOR RUNTIME */'));
const context=vm.createContext({eval:()=>{throw Error('eval forbidden');},Function:()=>{throw Error('Function forbidden');}});
vm.runInContext(runtime,context);
const {calculate,formatExpression,formatScientific}=context.FeelimeCalculator;
assert.strictEqual(formatScientific('1000000000000',15).result,'1 e+12');
assert.strictEqual(formatScientific('1000000000000',15).approximate,false);
assert.strictEqual(formatScientific('123456789012345',6).result,'1.23457 e+14');
assert.strictEqual(formatScientific('123456789012345',6).approximate,true);
for (const [input,formatted] of [['(1+2)×3','(1 + 2) × 3'],['-2+3','-2 + 3'],['2*-3','2 * -3'],['-(1+2)','-(1 + 2)'],['1e-20+2e-20','1e-20 + 2e-20']]) assert.strictEqual(formatExpression(input),formatted);
const cases = [
    ['0.1+0.2','0.3'], ['0.1+0.2-0.3','0'], ['0.1*0.2','0.02'],
    ['1.2/0.1','12'], ['(0.1+0.2)*3','0.9'], ['2(3+4)','14'],
    ['(2+3)(4+5)','45'], ['2+3*4','14'], ['(2+3)*4','20'],
    ['8/4/2','1'], ['4÷2×3','6'], ['-2*-3','6'], ['-(2+3)','-5'],
    ['+.5--.25','0.75'], ['0000.10','0.1'], ['2.','2'], ['-0','0'],
    ['1e-20+2e-20','3e-20'], ['1/8','0.125'],
    ['80%','0.8'], ['200×80%','160'], ['(20+30)%','0.5'], ['-2%','-0.02'], ['200+10%','200.1'], ['20%%','0.002'], ['0.1%+0.2%','0.003'],
    ['1/3','0.333333333333333'], ['2/3','0.666666666666667'], ['1/3*3','1'], ['1/3*3-1','0'], ['(1/7+2/7)*7','3'],
    ['999999999999999+1','1000000000000000'],
];
for (const [expression, result] of cases) assert.strictEqual(calculate(expression).result, result, expression);
for (const expression of ['', '1+', '.', '1..2', '1/0', '0/0', '(2+3', '2+3)', '1e1000', 'x=1', 'alert(1)', '1;2', '1'.repeat(201), '('.repeat(41)+'1'+')'.repeat(41)]) {
    assert(calculate(expression).error, 'reject ' + expression);
}
assert.strictEqual(calculate('0.1+0.2').approximate, false);
assert.strictEqual(calculate('1/3').approximate, true);
const giant='1'+'0'.repeat(80);
for (const expression of [giant+'+1-'+giant, '1e80+1-1e80', '1e999+1-1e999', '(1e80+0.01-1e80)×100']) {
    assert.strictEqual(calculate(expression).result,'1',expression);
    assert.strictEqual(calculate(expression).approximate,false,expression);
}
for (let n=1;n<=100;n++) {
    const a = n*37, b = n*19;
    assert.strictEqual(calculate(`(${a}/10+${b}/10)-${a+b}/10`).result,'0','finite decimals cancel exactly');
}
const sandbox = {eval: () => {throw Error('eval forbidden');}, Function: () => {throw Error('Function forbidden');}};
vm.createContext(sandbox);
vm.runInContext(runtime,sandbox);
assert.strictEqual(sandbox.FeelimeCalculator.calculate('0.1+0.2').result,'0.3','browser/legacy module works without eval or BigInt');
const metadata=JSON.parse(fs.readFileSync(path.join(__dirname,'../../third_party/decimal-js-light.json'),'utf8'));
for (const [file,sha] of Object.entries(metadata.files)) assert.strictEqual(require('crypto').createHash('sha256').update(fs.readFileSync(path.join(__dirname,'../..',file))).digest('hex'),sha,'pinned dependency '+file);
for (const file of Object.keys(metadata.files)) assert(source.includes(fs.readFileSync(path.join(__dirname,'../..',file),'utf8').trim()),'distributed dependency/license matches pinned source');
console.log('calculator: precision, parentheses, rounding, invalid expressions, browser compatibility and dependency checks PASS');
