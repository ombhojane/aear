Build a mobile web app called aear: a working prototype of a voice assistant that books an auto-rickshaw for a blind person, operated entirely by voice.

Your users and their languages: Blind and low-vision adults in Indian cities. They stand on a noisy roadside with a white cane in one hand and the phone in a pocket. They speak Hindi, Indian English, or both in one sentence (Hinglish), with Marathi, Gujarati, Tamil and Bengali accents. They cannot see the screen, so every result must be spoken.

Screen (one page, portrait, no login):
- Top half: a mock ride app called "ChaloRide" with a destination field, three vehicle icons (auto, bike, cab), a fare line and a confirm button. All buttons are icons with no text and no accessibility labels, on purpose.
- Bottom half: one giant "Tap to talk" area that stands in for the earbud tap, a status word (Ready, Listening, Working, Speaking) and a large high-contrast transcript of both sides.
- Preloaded data: Home = Thane West, Office = Andheri East, auto fare to Home = 86 rupees, driver = Ramesh, vehicle MH 04 AB 1234, pickup in 4 minutes.

Tech: browser speech recognition (hi-IN and en-IN), an LLM that turns the transcript into JSON {intent, destination, vehicle, reply_language, confidence 0 to 1}, and browser text-to-speech for all replies. Do not use keyword matching.

The voice flow, step by step:
1. The user taps once. Play a rising beep and set status to Listening. Stop after 1.5 seconds of silence or 8 seconds total, then play a falling beep.
2. The user says "Ghar ke liye auto book karo" (or "Book an auto to home").
3. aear says "Ghar ke liye auto dekh raha hoon." Meanwhile the mock app visibly operates itself: the destination fills with "Thane West", the auto icon is selected, and each simulated tap shows a ring for 600 ms.
4. aear says "Ghar ke liye auto, Thane West. 86 rupaye, 4 minute door. Book karoon?" and then listens automatically, with no tap needed.
5. The user says "haan" (or "yes", "book karo", "theek hai"). The confirm button is pressed and a success chime plays. aear says "Book ho gaya. Driver Ramesh, auto number MH 04 AB 1234, 4 minute mein aa raha hai."
6. If the user says "nahi", "cancel" or "ruko", aear says "Theek hai, kuch book nahi hua."
7. After booking, "Auto kahan hai?" gets "Ramesh 2 minute door hai." "Ride cancel karo" gets "Ramesh wali ride cancel karoon?" and cancels only on yes.

What the product says or shows back:
- Reply in the language of the user's last sentence: Hindi to Hindi, English to English, mixed to Hinglish.
- At most two short sentences per reply. Say numbers as words.
- Never read out the screen layout. Say only the outcome: place, price, time, driver.
- Tapping while aear is speaking stops it at once and starts listening.

Noise, accents, mixed languages and misheard input:
- Nothing heard, or confidence below 0.5: play a low double beep and say "Shor mein sunai nahi diya. Tap karke phir boliye."
- Two failures in a row: switch to step-by-step mode with yes/no questions, such as "Kya auto book karni hai? Haan ya nahi." In this mode one tap also means yes and two quick taps mean no, so it works when speech cannot.
- Accents and word variants: treat "aato", "riksha", "rickshaw" and "tuk tuk" as auto; "ghar", "home", "room" and "ghar pe" as Home; "haan", "ha", "yes", "ji" and "okay" as yes. Never ask someone to repeat because of pronunciation.
- Mixed languages: accept Hindi and English words in any order in one sentence, such as "Office ke liye cab book kar do please".
- Confidence between 0.5 and 0.8, or an unknown place: repeat what was heard and offer the closest saved place: "Maine 'Tane' suna. Thane West, yaani ghar? Haan ya nahi."
- Two possible meanings: ask one either-or question: "Auto ya cab?"
- Booking needs a clear yes. Silence or anything unclear means no booking, and aear says "Maine book nahi kiya."
- "Galat", "nahi nahi" or "ruko" at any point stops the current step and undoes it.
- No network or a speech error: "Network nahi hai. Kuch book nahi hua. Thodi der mein phir try kijiye."
- Add a small "Simulate traffic noise" switch that plays road noise and forces low confidence for demos.

Accessibility: label all aear controls for screen readers, use text of at least 20 px with high contrast, and give every state change its own sound.
