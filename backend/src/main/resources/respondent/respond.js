// Respondent page for /r/<token> and /r/k/<token>: the logic lives in respondCore.js.
import { start } from '/r/assets/respondCore.js';

start(document.getElementById('app'), window.fetch.bind(window));
