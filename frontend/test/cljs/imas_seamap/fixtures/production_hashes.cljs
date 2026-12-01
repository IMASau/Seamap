;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.fixtures.production-hashes
  "URL-hash fixtures captured from the live deployments, so that changes to
   encode-state / parse-state (proposal section 7) can be checked against real
   shareable URLs and not only against the current code's own output.

   To capture one: open the deployment, set up the state of interest, press the
   share control (or `c`), and copy everything after the `#` in the resulting
   URL. Add it below with a note of what state it carries. Prefer states that
   exercise deployment-specific paths: SOK boundaries on Seamap, data-in-region
   on TMA, current view + side-by-side + a non-default time period on NHAT.")

(def hashes
  "deployment id -> [{:note \"...\" :hash \"...\"} ...]"
  {:seamap-australia      []
   :tas-marine-atlas      []
   :seamap-antarctica     []
   :futures-of-seafood    []
   :natural-hazards-atlas []
   :tmag-kiosk            []})
