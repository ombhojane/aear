const screen = `[0] edit "Search for 'Biryani'" id=search_bar @540,220
[1] btn "Offers" @900,120
[2] txt "Recommended for you" @300,400
[3] btn "Paneer Tikka Masala ₹289" id=dish_card @540,620
[4] btn "Add" id=add_btn @920,640
[5] btn "Butter Naan ₹55" id=dish_card @540,820
[6] btn "Add" id=add_btn @920,840
[7] scroll id=menu_list @540,1200`;
for (const model of ["gemini-3.5-flash-lite", "gemini-3.6-flash"]) {
  process.env.OMI_AGENT_MODEL = model;
  const { agentStep } = await import(`./agent.ts?m=${model}`);
  const t = performance.now();
  const out = await agentStep({ goal: "add paneer tikka masala to cart on Swiggy", app: "Swiggy", step: 2, history: ["opened Swiggy", "tap [5] Haldiram's → ok"], screen: { pkg: "in.swiggy.android", elements: screen } });
  console.log(model, `${(performance.now() - t).toFixed(0)}ms`, JSON.stringify(out).slice(0, 200));
}
