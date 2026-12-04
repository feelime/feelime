#!/usr/bin/env node
// Copy the keyboard's authored symbol tables into the APK settings page.
// The keyboard may update independently, so neither page needs a new runtime asset.
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const assets = path.join(__dirname, '../app/src/main/assets');
const keyboard = fs.readFileSync(path.join(assets, 'keyboard/keyboard.js'), 'utf8');
const settingsPath = path.join(assets, 'settings/settings.js');
const settings = fs.readFileSync(settingsPath, 'utf8');

function readTable(name) {
    const declaration = new RegExp('^    const ' + name + ' = (\\[[\\s\\S]*?^    \\]);', 'm');
    const literal = keyboard.match(declaration)?.[1];
    if (!literal) throw new Error('Missing keyboard table ' + name);
    return vm.runInNewContext(literal, Object.create(null), { timeout: 1000 });
}

function rowsText(rows, indent) {
    return '[\n' + rows.map(row => indent + '    ' + JSON.stringify(row) + ',\n').join('') + indent + ']';
}

const entries = readTable('SYMBOL_CATEGORIES').filter(category => category.rows)
    .map(category => '    ' + category.id + ': ' + rowsText(category.rows, '    ') + ',');
const quotes = ['zh', 'en'].map(language => {
    const rows = readTable(language.toUpperCase() + '_QUOTE_ROWS');
    return '        ' + language + ': ' + rowsText(rows, '        ') + ',';
});
entries.push('    quote: {\n' + quotes.join('\n') + '\n    },');

const section = /^const SYMBOL_EDITOR_DEFAULTS = \{[\s\S]*?\};\n(?=\/\/ End generated symbol editor defaults\.)/m;
if (!section.test(settings)) throw new Error('Missing generated symbol editor section');
const output = settings.replace(section, () =>
    'const SYMBOL_EDITOR_DEFAULTS = {\n' + entries.join('\n') + '\n};\n');
if (process.argv.includes('--check')) {
    if (settings !== output) {
        console.error('Symbol editor defaults are stale. Run scripts/generate-legacy-web.sh.');
        process.exitCode = 1;
    }
} else if (settings !== output) {
    fs.writeFileSync(settingsPath, output);
}
