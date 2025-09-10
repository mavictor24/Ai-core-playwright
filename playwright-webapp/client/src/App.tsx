import './App.css'
import RemoteRunner from './components/RemoteRunner'
import { Env } from '@semoss/sdk/react';
import { runPixel } from "@semoss/sdk";
import { useInsight } from "@semoss/sdk-react";
import { useEffect, useState } from 'react';
import { CircularProgress } from '@mui/material';

function App() {

  const { insightId } = useInsight();
  const [metadata, setMetadata] = useState<Record<string, string>>({});
  const [sessionId, setSessionId] = useState<string>("");
  
  Env.update({
    MODULE: process.env.MODULE || '',
    ACCESS_KEY: process.env.ACCESS_KEY || '',
    SECRET_KEY: process.env.SECRET_KEY || ''
  });
  
  useEffect( () => { const init = async() => {
    fetchMetadata();
   
    let pixel = `Session ( )`;
    const res = await runPixel(pixel, insightId);
    const { output } = res.pixelReturn[0];
    console.log("Session ID:", output);

    setSessionId(output as string);
    };
    init();
}, [] );

async function fetchMetadata() {
    const res = await runPixel("Metadata ( )", insightId);
    const { output } = res.pixelReturn[0]
    setMetadata(output as Record<string, string>);
    console.log("Metadata:", output);
  };

  if(!sessionId) return (
    <div>
      <CircularProgress />
      <p>Loading session...</p>
  </div>
  );

  return (
      <>
          <RemoteRunner sessionId={sessionId} insightId={insightId} metadata={metadata} ></RemoteRunner>
      </>
  )
}

export default App
