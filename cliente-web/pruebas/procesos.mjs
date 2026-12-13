// Utilidades de procesos para las pruebas y la demostración (solo biblioteca estándar de Node).

import { spawnSync } from 'node:child_process';

/**
 * Mata un proceso y sus hijos. En Windows `java` puede ser un lanzador (javapath\java.exe) que arranca la JVM real
 * como hijo: matar solo al lanzador dejaría el programa vivo, así que se usa taskkill /T.
 */
export function matarArbol(proc) {
  if (proc.exitCode !== null) return;
  if (process.platform === 'win32') spawnSync('taskkill', ['/PID', String(proc.pid), '/T', '/F'], { stdio: 'ignore' });
  else proc.kill('SIGKILL');
}
