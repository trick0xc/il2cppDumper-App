// il2cppdumper - ajuda para hooks no Frida (16+).
//
// Copie o script.json para o aparelho e rode:
//   adb push script.json /data/local/tmp/script.json
//   frida -U -f <pacote> -l frida_hooks.js
//
// Depois, no console:  hook("Classe$$Metodo")  ou  find("Health")

const LIB = "%LIBRARY%";
const SCRIPT_JSON = "/data/local/tmp/script.json";

let methods = null;

function load() {
  if (methods !== null) return methods;
  methods = new Map();
  const data = JSON.parse(File.readAllText(SCRIPT_JSON));
  for (const m of data.ScriptMethod || []) methods.set(m.Name, { rva: m.Address, sig: m.Signature || "" });
  console.log("[il2cppdumper] " + methods.size + " metodos de " + SCRIPT_JSON);
  return methods;
}

function base() {
  const module = Process.findModuleByName(LIB);
  if (module === null) throw new Error(LIB + " ainda nao carregou");
  return module.base;
}

/** Lista os metodos cujo nome contem o texto. */
function find(text) {
  const out = [];
  for (const [name, m] of load()) if (name.indexOf(text) >= 0) out.push(name + "  0x" + m.rva.toString(16) + "  " + m.sig);
  out.slice(0, 200).forEach((line) => console.log(line));
  return out.length;
}

/** Hook por nome; callbacks opcionais { onEnter(args), onLeave(retval) }. */
function hook(name, callbacks) {
  const m = load().get(name);
  if (!m) throw new Error("metodo nao achado: " + name);
  const address = base().add(m.rva);
  return Interceptor.attach(address, callbacks || {
    onEnter(args) { console.log("-> " + name + "  this=" + args[0]); },
    onLeave(retval) { console.log("<- " + name + "  ret=" + retval); },
  });
}

// Espera a lib carregar antes de deixar usar.
const wait = setInterval(() => {
  if (Process.findModuleByName(LIB) !== null) {
    clearInterval(wait);
    console.log("[il2cppdumper] " + LIB + " em " + base() + "; use find(\"texto\") e hook(\"Classe$$Metodo\")");
  }
}, 250);

globalThis.find = find;
globalThis.hook = hook;
